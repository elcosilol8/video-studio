@file:Suppress("TooManyFunctions")

package com.rotalex.videostudio.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.AccountStatus
import com.rotalex.videostudio.core.domain.StudioProject

internal fun filterProjects(
    projects: List<StudioProject>,
    query: String,
): List<StudioProject> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return projects
    return projects.filter {
        it.name.lowercase().contains(needle) ||
            it.account.lowercase().contains(needle) ||
            it.id.lowercase().contains(needle)
    }
}

internal fun filterAccounts(
    accounts: List<Account>,
    query: String,
): List<Account> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return accounts
    return accounts.filter {
        it.label.lowercase().contains(needle) ||
            it.id.lowercase().contains(needle) ||
            it.seed.lowercase().contains(needle)
    }
}

internal fun accountIdError(id: String): String? =
    when {
        id.isBlank() -> "El identificador es obligatorio."
        !id.all { it.isLowerCase() || it.isDigit() || it == '_' || it == '-' } ->
            "Usá minúsculas, números, guión o guión bajo."
        else -> null
    }

/** Material search bar filtering the library in place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchField(
    query: String,
    label: String,
    onQueryChange: (String) -> Unit,
) {
    SearchBar(
        inputField = {
            SearchBarDefaults.InputField(
                query = query,
                onQueryChange = onQueryChange,
                onSearch = {},
                expanded = false,
                onExpandedChange = {},
                placeholder = { Text(label) },
                leadingIcon = { Icon(StudioIcons.Search, contentDescription = null) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(StudioIcons.Close, contentDescription = "Limpiar búsqueda")
                            }
                        }
                    } else {
                        null
                    },
            )
        },
        expanded = false,
        onExpandedChange = {},
        modifier = Modifier.fillMaxWidth().testTag("library-search"),
    ) {}
}

/** Tonal avatar disc for library list items. */
@Composable
internal fun LibraryAvatar(icon: ImageVector) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

/** Per-item overflow menu: edit and delete, nothing else. */
@Composable
internal fun ItemOverflowMenu(
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(StudioIcons.MoreVert, contentDescription = "Más opciones")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Editar") },
                leadingIcon = { Icon(StudioIcons.Edit, contentDescription = null) },
                onClick = {
                    expanded = false
                    onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text("Eliminar") },
                leadingIcon = { Icon(StudioIcons.Delete, contentDescription = null) },
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

/** Account section header above its grouped projects. */
@Composable
internal fun AccountSectionHeader(
    label: String,
    count: Int,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        LibraryAvatar(StudioIcons.Person)
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(
                if (count == 1) "1 proyecto" else "$count proyectos",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun EmptyLibraryCard(
    icon: ImageVector,
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(20.dp),
        ) {
            LibraryAvatar(icon)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAction) {
                Icon(StudioIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text(actionLabel)
            }
        }
    }
}

@Composable
internal fun ConfirmDeleteDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(StudioIcons.Delete, contentDescription = null) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Eliminar", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

/**
 * Projects destination: search bar, elevated project cards
 * (tap opens the editor, overflow edits/deletes) and the
 * extended FAB as the single create action.
 */
@Composable
internal fun ProjectsLibrary(
    holder: EditorShellState,
    openCreateOnStart: Boolean = false,
    onOpenEditor: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(openCreateOnStart) }
    var editing by remember { mutableStateOf<StudioProject?>(null) }
    var deleting by remember { mutableStateOf<StudioProject?>(null) }
    Box(modifier = Modifier.fillMaxSize()) {
        ProjectsList(
            modifier = Modifier.align(Alignment.TopCenter),
            holder = holder,
            query = query,
            onQueryChange = { query = it },
            onCreate = { creating = true },
            onOpenEditor = onOpenEditor,
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )
        ExtendedFloatingActionButton(
            onClick = { creating = true },
            icon = { Icon(StudioIcons.Add, contentDescription = null) },
            text = { Text("Nuevo proyecto") },
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .testTag("create-project"),
        )
    }
    ProjectDialogs(
        holder = holder,
        creating = creating,
        editing = editing,
        deleting = deleting,
        onDismissCreate = { creating = false },
        onDismissEdit = { editing = null },
        onDismissDelete = { deleting = null },
    )
}

/** Search bar, loading/empty states and account-grouped projects. */
@Suppress("LongParameterList")
@Composable
private fun ProjectsList(
    modifier: Modifier,
    holder: EditorShellState,
    query: String,
    onQueryChange: (String) -> Unit,
    onCreate: () -> Unit,
    onOpenEditor: () -> Unit,
    onEdit: (StudioProject) -> Unit,
    onDelete: (StudioProject) -> Unit,
) {
    val visible = filterProjects(holder.projects, query)
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 96.dp,
            ),
        modifier =
            modifier
                .fillMaxSize()
                .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        item {
            SearchField(query, "Buscar proyectos", onQueryChange)
        }
        if (holder.loading) {
            item { LibraryLoadingItem() }
        }
        if (!holder.loading && visible.isEmpty()) {
            item {
                EmptyLibraryCard(
                    icon = StudioIcons.Folder,
                    title =
                        if (holder.projects.isEmpty()) {
                            "Todavía no hay proyectos"
                        } else {
                            "Sin resultados"
                        },
                    body =
                        "Creá el primero acá: se guarda en el servidor " +
                            "y queda listo para editar.",
                    actionLabel = "Crear proyecto",
                    onAction = onCreate,
                )
            }
        }
        projectSections(holder, visible, onOpenEditor, onEdit, onDelete)
    }
}

/** Loading progress with its caption, shared by both libraries. */
@Composable
internal fun LibraryLoadingItem() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(
            "Consultando el servidor…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Clean sections grouped by account: one section header per
 * account, its projects under it. No extra toolbar or header
 * row above the search bar.
 */
private fun LazyListScope.projectSections(
    holder: EditorShellState,
    visible: List<StudioProject>,
    onOpenEditor: () -> Unit,
    onEdit: (StudioProject) -> Unit,
    onDelete: (StudioProject) -> Unit,
) {
    val grouped =
        visible
            .groupBy { it.account }
            .entries
            .sortedBy { (accountId, _) ->
                holder.accounts.firstOrNull { it.id == accountId }?.label
                    ?: accountId
            }
    grouped.forEach { (accountId, accountProjects) ->
        item(key = "section-$accountId") {
            AccountSectionHeader(
                label =
                    holder.accounts
                        .firstOrNull { it.id == accountId }
                        ?.label ?: accountId,
                count = accountProjects.size,
            )
        }
        items(accountProjects, key = { it.id }) { project ->
            ProjectCard(
                project = project,
                onOpen = {
                    holder.loadProject(project, holder.scope)
                    onOpenEditor()
                },
                onEdit = { onEdit(project) },
                onDelete = { onDelete(project) },
            )
        }
    }
}

/** Create, edit and delete dialogs for the projects library. */
@Suppress("LongParameterList")
@Composable
private fun ProjectDialogs(
    holder: EditorShellState,
    creating: Boolean,
    editing: StudioProject?,
    deleting: StudioProject?,
    onDismissCreate: () -> Unit,
    onDismissEdit: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    if (creating) {
        ProjectFormDialog(
            title = "Nuevo proyecto",
            initialName = "",
            initialAccount =
                holder.accounts
                    .firstOrNull()
                    ?.id
                    .orEmpty(),
            accounts = holder.accounts,
            onDismiss = onDismissCreate,
            onSubmit = { name, account ->
                onDismissCreate()
                holder.createProject(name, account)
            },
        )
    }
    editing?.let { project ->
        ProjectFormDialog(
            title = "Editar proyecto",
            initialName = project.name,
            initialAccount = project.account,
            accounts = holder.accounts,
            onDismiss = onDismissEdit,
            onSubmit = { name, account ->
                onDismissEdit()
                holder.updateProject(project, name, account)
            },
        )
    }
    deleting?.let { project ->
        ConfirmDeleteDialog(
            title = "Eliminar proyecto",
            body = "Se elimina “${project.name}” del servidor. No se puede deshacer.",
            onDismiss = onDismissDelete,
            onConfirm = {
                onDismissDelete()
                holder.deleteProject(project)
            },
        )
    }
}

@Composable
private fun ProjectCard(
    project: StudioProject,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().testTag("project-${project.id}"),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    if (project.cues.size == 1) "1 escena" else "${project.cues.size} escenas",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = { LibraryAvatar(StudioIcons.Folder) },
            trailingContent = { ItemOverflowMenu(onEdit = onEdit, onDelete = onDelete) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ProjectFormDialog(
    title: String,
    initialName: String,
    initialAccount: String,
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onSubmit: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var account by remember { mutableStateOf(initialAccount) }
    val valid = name.isNotBlank() && account.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(StudioIcons.Folder, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nombre") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("project-name"),
                )
                if (accounts.isEmpty()) {
                    OutlinedTextField(
                        value = account,
                        onValueChange = { account = it },
                        label = { Text("Identificador de cuenta") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("Cuenta", style = MaterialTheme.typography.labelLarge)
                    accounts.forEach { item ->
                        FilterChip(
                            selected = account == item.id,
                            onClick = { account = item.id },
                            label = { Text(item.label, maxLines = 1) },
                            leadingIcon =
                                if (account == item.id) {
                                    {
                                        Icon(
                                            StudioIcons.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(name.trim(), account.trim()) },
                enabled = valid,
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/**
 * Accounts destination: same Material library pattern as
 * projects — search bar, cards with overflow, extended FAB.
 */
@Composable
internal fun AccountsLibrary(holder: EditorShellState) {
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Account?>(null) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    Box(modifier = Modifier.fillMaxSize()) {
        AccountsList(
            modifier = Modifier.align(Alignment.TopCenter),
            holder = holder,
            query = query,
            onQueryChange = { query = it },
            onCreate = { creating = true },
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )
        ExtendedFloatingActionButton(
            onClick = { creating = true },
            icon = { Icon(StudioIcons.Add, contentDescription = null) },
            text = { Text("Nueva cuenta") },
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .testTag("create-account"),
        )
    }
    AccountDialogs(
        holder = holder,
        creating = creating,
        editing = editing,
        deleting = deleting,
        onDismissCreate = { creating = false },
        onDismissEdit = { editing = null },
        onDismissDelete = { deleting = null },
    )
}

/** Search bar, loading/empty states and the account cards. */
@Suppress("LongParameterList")
@Composable
private fun AccountsList(
    modifier: Modifier,
    holder: EditorShellState,
    query: String,
    onQueryChange: (String) -> Unit,
    onCreate: () -> Unit,
    onEdit: (Account) -> Unit,
    onDelete: (Account) -> Unit,
) {
    val visible = filterAccounts(holder.accounts, query)
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 96.dp,
            ),
        modifier =
            modifier
                .fillMaxSize()
                .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        item {
            SearchField(query, "Buscar cuentas", onQueryChange)
        }
        if (holder.loading) {
            item { LibraryLoadingItem() }
        }
        if (!holder.loading && visible.isEmpty()) {
            item {
                EmptyLibraryCard(
                    icon = StudioIcons.Person,
                    title =
                        if (holder.accounts.isEmpty()) {
                            "Todavía no hay cuentas"
                        } else {
                            "Sin resultados"
                        },
                    body = "Una cuenta define el color, la variante y la voz de sus proyectos.",
                    actionLabel = "Crear cuenta",
                    onAction = onCreate,
                )
            }
        }
        items(visible, key = { it.id }) { account ->
            AccountCard(
                account = account,
                onEdit = { onEdit(account) },
                onDelete = { onDelete(account) },
            )
        }
    }
}

/** Create, edit and delete dialogs for the accounts library. */
@Suppress("LongParameterList")
@Composable
private fun AccountDialogs(
    holder: EditorShellState,
    creating: Boolean,
    editing: Account?,
    deleting: Account?,
    onDismissCreate: () -> Unit,
    onDismissEdit: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    if (creating) {
        AccountFormDialog(
            title = "Nueva cuenta",
            initial = null,
            onDismiss = onDismissCreate,
            onSubmit = { form ->
                onDismissCreate()
                holder.createAccount(form)
            },
        )
    }
    editing?.let { account ->
        AccountFormDialog(
            title = "Editar cuenta",
            initial = account,
            onDismiss = onDismissEdit,
            onSubmit = { form ->
                onDismissEdit()
                holder.updateAccount(account, form)
            },
        )
    }
    deleting?.let { account ->
        ConfirmDeleteDialog(
            title = "Eliminar cuenta",
            body = "Se elimina “${account.label}” del servidor. No se puede deshacer.",
            onDismiss = onDismissDelete,
            onConfirm = {
                onDismissDelete()
                holder.deleteAccount(account)
            },
        )
    }
}

@Composable
private fun AccountCard(
    account: Account,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth().testTag("account-${account.id}"),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    account.label,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    accountStatusLabel(account.status) + " · Voz " +
                        account.voiceId.replaceFirstChar { it.uppercase() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = { LibraryAvatar(StudioIcons.Person) },
            trailingContent = { ItemOverflowMenu(onEdit = onEdit, onDelete = onDelete) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Account status as the Spanish label shown in the library. */
internal fun accountStatusLabel(status: AccountStatus): String =
    when (status) {
        AccountStatus.ACTIVE -> "Activa"
        AccountStatus.PAUSED -> "Pausada"
        AccountStatus.ARCHIVED -> "Archivada"
    }

internal data class AccountForm(
    val id: String,
    val label: String,
    val seed: String,
    val variant: String,
    val voiceId: String,
    val status: AccountStatus,
)

@Composable
private fun AccountFormDialog(
    title: String,
    initial: Account?,
    onDismiss: () -> Unit,
    onSubmit: (AccountForm) -> Unit,
) {
    var id by remember { mutableStateOf(initial?.id.orEmpty()) }
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    var seed by remember { mutableStateOf(initial?.seed.orEmpty()) }
    var variant by remember { mutableStateOf(initial?.variant ?: "dark") }
    var voiceId by remember { mutableStateOf(initial?.voiceId ?: "helio") }
    var status by remember { mutableStateOf(initial?.status ?: AccountStatus.ACTIVE) }
    val idError = accountIdError(id)
    val valid =
        idError == null &&
            label.isNotBlank() &&
            seed.isNotBlank() &&
            variant.isNotBlank() &&
            voiceId.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(StudioIcons.Person, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                AccountTextField(id, "Identificador", initial == null) { id = it }
                idError?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                AccountTextField(label, "Nombre visible", true) { label = it }
                AccountTextField(seed, "Color base", true) { seed = it }
                AccountTextField(variant, "Variante", true) { variant = it }
                AccountTextField(voiceId, "Voz", true) { voiceId = it }
                AccountStatusChips(status) { status = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(name.trim(), account.trim()) },
                enabled = valid,
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/**
 * Accounts destination: same Material library pattern as
 * projects — search bar, cards with overflow, extended FAB.
 */
@Composable
internal fun AccountsLibrary(holder: EditorShellState) {
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Account?>(null) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    Box(modifier = Modifier.fillMaxSize()) {
        AccountsList(
            modifier = Modifier.align(Alignment.TopCenter),
            holder = holder,
            query = query,
            onQueryChange = { query = it },
            onCreate = { creating = true },
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )
        ExtendedFloatingActionButton(
            onClick = { creating = true },
            icon = { Icon(StudioIcons.Add, contentDescription = null) },
            text = { Text("Nueva cuenta") },
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .testTag("create-account"),
        )
    }
    AccountDialogs(
        holder = holder,
        creating = creating,
        editing = editing,
        deleting = deleting,
        onDismissCreate = { creating = false },
        onDismissEdit = { editing = null },
        onDismissDelete = { deleting = null },
    )
}

/** Search bar, loading/empty states and the account cards. */
@Suppress("LongParameterList")
@Composable
private fun AccountsList(
    modifier: Modifier,
    holder: EditorShellState,
    query: String,
    onQueryChange: (String) -> Unit,
    onCreate: () -> Unit,
    onEdit: (Account) -> Unit,
    onDelete: (Account) -> Unit,
) {
    val visible = filterAccounts(holder.accounts, query)
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 96.dp,
            ),
        modifier =
            modifier
                .fillMaxSize()
                .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        item {
            SearchField(query, "Buscar cuentas", onQueryChange)
        }
        if (holder.loading) {
            item { LibraryLoadingItem() }
        }
        if (!holder.loading && visible.isEmpty()) {
            item {
                EmptyLibraryCard(
                    icon = StudioIcons.Person,
                    title =
                        if (holder.accounts.isEmpty()) {
                            "Todavía no hay cuentas"
                        } else {
                            "Sin resultados"
                        },
                    body = "Una cuenta define el color, la variante y la voz de sus proyectos.",
                    actionLabel = "Crear cuenta",
                    onAction = onCreate,
                )
            }
        }
        items(visible, key = { it.id }) { account ->
            AccountCard(
                account = account,
                onEdit = { onEdit(account) },
                onDelete = { onDelete(account) },
            )
        }
    }
}

/** Create, edit and delete dialogs for the accounts library. */
@Suppress("LongParameterList")
@Composable
private fun AccountDialogs(
    holder: EditorShellState,
    creating: Boolean,
    editing: Account?,
    deleting: Account?,
    onDismissCreate: () -> Unit,
    onDismissEdit: () -> Unit,
    onDismissDelete: () -> Unit,
) {
    if (creating) {
        AccountFormDialog(
            title = "Nueva cuenta",
            initial = null,
            onDismiss = onDismissCreate,
            onSubmit = { form ->
                onDismissCreate()
                holder.createAccount(form)
            },
        )
    }
    editing?.let { account ->
        AccountFormDialog(
            title = "Editar cuenta",
            initial = account,
            onDismiss = onDismissEdit,
            onSubmit = { form ->
                onDismissEdit()
                holder.updateAccount(account, form)
            },
        )
    }
    deleting?.let { account ->
        ConfirmDeleteDialog(
            title = "Eliminar cuenta",
            body = "Se elimina “${account.label}” del servidor. No se puede deshacer.",
            onDismiss = onDismissDelete,
            onConfirm = {
                onDismissDelete()
                holder.deleteAccount(account)
            },
        )
    }
}

@Composable
private fun AccountCard(
    account: Account,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(
        onClick = onEdit,
        modifier = Modifier.fillMaxWidth().testTag("account-${account.id}"),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    account.label,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    accountStatusLabel(account.status) + " · Voz " +
                        account.voiceId.replaceFirstChar { it.uppercase() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = { LibraryAvatar(StudioIcons.Person) },
            trailingContent = { ItemOverflowMenu(onEdit = onEdit, onDelete = onDelete) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Account status as the Spanish label shown in the library. */
internal fun accountStatusLabel(status: AccountStatus): String =
    when (status) {
        AccountStatus.ACTIVE -> "Activa"
        AccountStatus.PAUSED -> "Pausada"
        AccountStatus.ARCHIVED -> "Archivada"
    }

internal data class AccountForm(
    val id: String,
    val label: String,
    val seed: String,
    val variant: String,
    val voiceId: String,
    val status: AccountStatus,
)

@Composable
private fun AccountFormDialog(
    title: String,
    initial: Account?,
    onDismiss: () -> Unit,
    onSubmit: (AccountForm) -> Unit,
) {
    var id by remember { mutableStateOf(initial?.id.orEmpty()) }
    var label by remember { mutableStateOf(initial?.label.orEmpty()) }
    var seed by remember { mutableStateOf(initial?.seed.orEmpty()) }
    var variant by remember { mutableStateOf(initial?.variant ?: "dark") }
    var voiceId by remember { mutableStateOf(initial?.voiceId ?: "helio") }
    var status by remember { mutableStateOf(initial?.status ?: AccountStatus.ACTIVE) }
    val idError = accountIdError(id)
    val valid =
        idError == null &&
            label.isNotBlank() &&
            seed.isNotBlank() &&
            variant.isNotBlank() &&
            voiceId.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(StudioIcons.Person, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                AccountTextField(id, "Identificador", initial == null) { id = it }
                idError?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                AccountTextField(label, "Nombre visible", true) { label = it }
                AccountTextField(seed, "Color base", true) { seed = it }
                AccountTextField(variant, "Variante", true) { variant = it }
                AccountTextField(voiceId, "Voz", true) { voiceId = it }
                AccountStatusChips(status) { status = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSubmit(
                        AccountForm(
                            id.trim(),
                            label.trim(),
                            seed.trim(),
                            variant.trim(),
                            voiceId.trim(),
                            status,
                        ),
                    )
                },
                enabled = valid,
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Account status choices as single-choice filter chips. */
@Composable
private fun AccountStatusChips(
    status: AccountStatus,
    onSelect: (AccountStatus) -> Unit,
) {
    Text("Estado", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AccountStatus.entries.forEach { item ->
            FilterChip(
                selected = status == item,
                onClick = { onSelect(item) },
                label = { Text(accountStatusLabel(item)) },
                leadingIcon =
                    if (status == item) {
                        {
                            Icon(
                                StudioIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
            )
        }
    }
}

@Composable
private fun AccountTextField(
    value: String,
    label: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}
