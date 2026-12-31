package com.rotalex.videostudio.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.core.domain.StudioProject

private const val CARD_MIN_WIDTH_DP: Int = 260
private const val SECTION_CONTENT_MAX_WIDTH_DP: Int = 960

/**
 * Projects grid: sample cards badged as example data while
 * offline, real server projects once connected. Opening a card
 * always works (locally for samples); create/delete need the
 * server and say why they are disabled.
 */
@Composable
internal fun ProjectsSection(state: StudioAppState) {
    var newName by remember { mutableStateOf("") }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = CARD_MIN_WIDTH_DP.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = SECTION_CONTENT_MAX_WIDTH_DP.dp)
                .padding(16.dp)
                .testTag("projects-section"),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PlaceholderBanner(state)
                NewProjectRow(state, newName) { newName = it }
            }
        }
        if (state.projects.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "El servidor no tiene proyectos todavía. Creá el primero arriba.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        items(state.projects, key = { it.id }) { project ->
            ProjectCard(state, project)
        }
    }
}

@Composable
private fun NewProjectRow(
    state: StudioAppState,
    name: String,
    onNameChange: (String) -> Unit,
) {
    val enabled = state.phase.serverActionsEnabled
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                label = { Text("Nombre del proyecto nuevo") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.weight(1f).testTag("new-project-name"),
            )
            Button(
                onClick = {
                    state.createProject(name.trim())
                    onNameChange("")
                },
                enabled = enabled && name.isNotBlank(),
                modifier = Modifier.padding(start = 12.dp).testTag("create-project"),
            ) { Text("Nuevo proyecto") }
        }
        DisabledReasonText(state)
    }
}

/** Visible reason server actions are disabled; nothing when connected. */
@Composable
internal fun DisabledReasonText(state: StudioAppState) {
    state.phase.disabledReason()?.let { reason ->
        Text(
            reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("disabled-reason"),
        )
    }
}

@Composable
private fun ProjectCard(
    state: StudioAppState,
    project: StudioProject,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("project-" + project.id)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (state.phase.showsPlaceholder) SampleBadge()
            }
            Text(
                "Cuenta: " + project.account + " · " + project.cues.size + " cues",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                project.cues.firstOrNull()?.onText ?: "Sin cues todavía",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
            )
            ProjectCardActions(state, project)
        }
    }
}

@Composable
private fun ProjectCardActions(
    state: StudioAppState,
    project: StudioProject,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { state.openProject(project) },
            modifier = Modifier.testTag("open-" + project.id),
        ) { Text("Abrir en editor") }
        OutlinedButton(
            onClick = { state.deleteProject(project) },
            enabled = state.phase.serverActionsEnabled,
            modifier =
                Modifier
                    .testTag("delete-" + project.id)
                    .semantics {
                        contentDescription =
                            "Eliminar " + project.name +
                            (state.phase.disabledReason()?.let { ". $it" } ?: "")
                    },
        ) { Text("Eliminar") }
    }
}

/**
 * Render jobs: sample jobs in every status while offline, real
 * queue once connected. Status filters work locally in both
 * modes; cancel/refresh need the server.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JobsSection(state: StudioAppState) {
    var filter by remember { mutableStateOf<String?>(null) }
    val visible = state.jobs.filter { filter == null || it.status == filter }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = CARD_MIN_WIDTH_DP.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .widthIn(max = SECTION_CONTENT_MAX_WIDTH_DP.dp)
                .padding(16.dp)
                .testTag("jobs-section"),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PlaceholderBanner(state)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JobFilterChip("Todos", filter == null) { filter = null }
                    JobFilterChip("En cola", filter == StudioJobDto.STATUS_QUEUED) {
                        filter = StudioJobDto.STATUS_QUEUED
                    }
                    JobFilterChip("Renderizando", filter == StudioJobDto.STATUS_RUNNING) {
                        filter = StudioJobDto.STATUS_RUNNING
                    }
                    JobFilterChip("Listos", filter == StudioJobDto.STATUS_DONE) {
                        filter = StudioJobDto.STATUS_DONE
                    }
                    JobFilterChip("Fallidos", filter == StudioJobDto.STATUS_FAILED) {
                        filter = StudioJobDto.STATUS_FAILED
                    }
                }
                DisabledReasonText(state)
            }
        }
        if (visible.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "No hay jobs con ese estado.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        items(visible, key = { it.id }) { job ->
            JobCard(state, job)
        }
    }
}

@Composable
private fun JobFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(onClick = onClick) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick) { Text(label) }
    }
}

internal fun jobStatusLabel(status: String): String =
    when (status) {
        StudioJobDto.STATUS_QUEUED -> "En cola"
        StudioJobDto.STATUS_RUNNING -> "Renderizando"
        StudioJobDto.STATUS_DONE -> "Listo"
        StudioJobDto.STATUS_FAILED -> "Fallido"
        StudioJobDto.STATUS_CANCELLED -> "Cancelado"
        else -> status
    }

@Composable
private fun JobCard(
    state: StudioAppState,
    job: StudioJobDto,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("job-" + job.id)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    job.slug,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (state.phase.showsPlaceholder) SampleBadge()
            }
            Text(
                jobStatusLabel(job.status) + " · " + (job.progress * PERCENT).toInt() + "%",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { job.progress.toFloat().coerceIn(0f, 1f) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription =
                                "Progreso " + (job.progress * PERCENT).toInt() + " por ciento"
                        },
            )
            if (job.message.isNotBlank()) {
                Text(job.message, style = MaterialTheme.typography.bodySmall)
            }
            job.error?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (job.artifacts.isNotEmpty()) {
                Text(
                    "Salida: " + job.artifacts.joinToString(),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = { state.cancelJob(job) },
                enabled = state.phase.serverActionsEnabled && !job.terminal,
                modifier = Modifier.testTag("cancel-" + job.id),
            ) { Text("Cancelar job") }
        }
    }
}

private const val PERCENT: Int = 100
