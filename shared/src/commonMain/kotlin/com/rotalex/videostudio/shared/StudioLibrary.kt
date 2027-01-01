@file:Suppress("TooManyFunctions")

package com.rotalex.videostudio.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

internal fun accountIdError(id: String): String? = when {
    id.isBlank() -> "El id es obligatorio."
    !id.all { it.isLowerCase() || it.isDigit() || it == '_' || it == '-' } ->
        "Usá minúsculas, números, guión o guión bajo."
    else -> null
}

@Composable
internal fun LibraryHeader(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(onClick = onAction) { Text(actionLabel) }
    }
}

@Composable
internal fun SearchField(
    query: String,
    label: String,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("library-search"),
    )
}

@Composable
internal fun EmptyLibraryCard(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(20.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAction) { Text(actionLabel) }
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
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            Button(onClick = onConfirm) { Text("Eliminar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@Composable
internal fun ProjectsLibrary(holder: EditorShellState, onOpenEditor: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<StudioProject?>(null) }
    var deleting by remember { mutableStateOf<StudioProject?>(null) }
    val visible = filterProjects(holder.projects, query)
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        LibraryHeader(
            title = "Proyectos",
            subtitle = "${holder.projects.size} en el servidor",
            actionLabel = "Nuevo proyecto",
            onAction = { creating = true },
        )
        SearchField(query, "Buscar por nombre, cuenta o id") { query = it }
        if (holder.loading) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text("Consultando el servidor…")
            }
        }
        if (!holder.loading && visible.isEmpty()) {
            EmptyLibraryCard(
                title = if (holder.projects.isEmpty()) "Todavía no hay proyectos" else "Sin resultados",
                body = "Creá el primero acá: se guarda en el servidor y queda listo para editar.",
                actionLabel = "Crear proyecto",
                onAction = { creating = true },
            )
        }
        visible.forEach { project ->
            ProjectCard(
                project = project,
                onOpen = {
                    holder.loadProject(project, holder.scope)
                    onOpenEditor()
                },
                onEdit = { editing = project },
                onDelete = { deleting = project },
            )
        }
        Spacer(modifier = Modifier.height(72.dp))
    }
    if (creating) {
        ProjectFormDialog(
            title = "Nuevo proyecto",
            initialName = "",
            initialAccount = holder.accounts.firstOrNull()?.id.orEmpty(),
            accounts = holder.accounts,
            onDismiss = { creating = false },
            onSubmit = { name, account ->
                creating = false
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
            onDismiss = { editing = null },
            onSubmit = { name, account ->
                editing = null
                holder.updateProject(project, name, account)
            },
        )
    }
    deleting?.let { project ->
        ConfirmDeleteDialog(
            title = "Eliminar proyecto",
            body = "Se elimina “${project.name}” del servidor. No se puede deshacer.",
            onDismiss = { deleting = null },
            onConfirm = {
                deleting = null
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
    Card(modifier = Modifier.fillMaxWidth().testTag("project-${project.id}")) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(
                project.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Cuenta ${project.account} · ${project.cues.size} cues · ${project.id}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) { Text("Abrir") }
                OutlinedButton(onClick = onEdit) { Text("Editar") }
                TextButton(onClick = onDelete) { Text("Eliminar") }
            }
        }
    }
}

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
                        label = { Text("Id de cuenta") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("Cuenta", style = MaterialTheme.typography.labelLarge)
                    accounts.forEach { item ->
                        FilterChip(
                            selected = account == item.id,
                            onClick = { account = item.id },
                            label = { Text("${item.label} (${item.id})") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(name.trim(), account.trim()) },
                enabled = valid,
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
internal fun AccountsLibrary(holder: EditorShellState) {
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Account?>(null) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    val visible = filterAccounts(holder.accounts, query)
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        LibraryHeader(
            title = "Cuentas",
            subtitle = "${holder.accounts.size} en el servidor",
            actionLabel = "Nueva cuenta",
            onAction = { creating = true },
        )
        SearchField(query, "Buscar por nombre, id o seed") { query = it }
        if (holder.loading) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text("Consultando el servidor…")
            }
        }
        if (!holder.loading && visible.isEmpty()) {
            EmptyLibraryCard(
                title = if (holder.accounts.isEmpty()) "Todavía no hay cuentas" else "Sin resultados",
                body = "Una cuenta define seed, variante y voz para sus proyectos.",
                actionLabel = "Crear cuenta",
                onAction = { creating = true },
            )
        }
        visible.forEach { account ->
            AccountCard(
                account = account,
                onEdit = { editing = account },
                onDelete = { deleting = account },
            )
        }
        Spacer(modifier = Modifier.height(72.dp))
    }
    if (creating) {
        AccountFormDialog(
            title = "Nueva cuenta",
            initial = null,
            onDismiss = { creating = false },
            onSubmit = { form ->
                creating = false
                holder.createAccount(form)
            },
        )
    }
    editing?.let { account ->
        AccountFormDialog(
            title = "Editar cuenta",
            initial = account,
            onDismiss = { editing = null },
            onSubmit = { form ->
                editing = null
                holder.updateAccount(account, form)
            },
        )
    }
    deleting?.let { account ->
        ConfirmDeleteDialog(
            title = "Eliminar cuenta",
            body = "Se elimina “${account.label}” (${account.id}) del servidor.",
            onDismiss = { deleting = null },
            onConfirm = {
                deleting = null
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
    Card(modifier = Modifier.fillMaxWidth().testTag("account-${account.id}")) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Text(account.label, style = MaterialTheme.typography.titleMedium)
            Text(
                "${account.id} · seed ${account.seed} · ${account.variant} · voz ${account.voiceId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Estado: ${account.status.name.lowercase()} · receta ${account.recipe.name}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit) { Text("Editar") }
                TextButton(onClick = onDelete) { Text("Eliminar") }
            }
        }
    }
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
    val valid = idError == null && label.isNotBlank() && seed.isNotBlank() &&
        variant.isNotBlank() && voiceId.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                AccountTextField(id, "Id", initial == null) { id = it }
                idError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
                AccountTextField(label, "Nombre visible", true) { label = it }
                AccountTextField(seed, "Seed de color", true) { seed = it }
                AccountTextField(variant, "Variante", true) { variant = it }
                AccountTextField(voiceId, "Voz", true) { voiceId = it }
                Text("Estado", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountStatus.entries.forEach { item ->
                        FilterChip(
                            selected = status == item,
                            onClick = { status = item },
                            label = { Text(item.name.lowercase()) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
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
