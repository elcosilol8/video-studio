package com.rotalex.videostudio.shared

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Cue list as Material list items: the selected cue carries the
 * secondary-container indicator, tap selects and seeks.
 */
@Composable
internal fun CuesSectionContent(holder: EditorShellState) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        Text("Escenas", style = MaterialTheme.typography.titleMedium)
        holder.state.project?.cues.orEmpty().forEach { cue ->
            val selected = cue.beatId == holder.state.selectedBeatId
            ListItem(
                headlineContent = { Text(cue.onText, maxLines = 2) },
                leadingContent = {
                    Icon(
                        StudioIcons.PlayArrow,
                        contentDescription = null,
                        tint =
                            if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                },
                colors =
                    ListItemDefaults.colors(
                        containerColor =
                            if (selected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                Color.Transparent
                            },
                    ),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            holder.state =
                                holder.state
                                    .selectCue(cue.beatId)
                                    .setPlayhead(cue.startFrame)
                        }.testTag("cue-${cue.beatId}"),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        CueEditorContent(holder)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CueEditorContent(holder: EditorShellState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CueTextEditor(holder)
        CueActionRows(holder)
    }
}

@Composable
internal fun CueTextEditor(holder: EditorShellState) {
    val selectedCue = holder.selectedCue
    OutlinedTextField(
        value = holder.draft,
        onValueChange = { holder.draft = it },
        label = { Text("Texto en pantalla") },
        modifier = Modifier.fillMaxWidth().testTag("cue-text"),
    )
    Button(
        onClick = {
            holder.state.selectedBeatId?.let { beatId ->
                holder.state = holder.state.editCueText(beatId, holder.draft)
            }
        },
        enabled = selectedCue != null && holder.draft != selectedCue.onText,
        modifier = Modifier.testTag("apply-text"),
    ) {
        Icon(StudioIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.size(8.dp))
        Text("Aplicar texto")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CueActionRows(holder: EditorShellState) {
    val selectedCue = holder.selectedCue
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                holder.state.selectedBeatId?.let { beatId ->
                    holder.state = holder.state.stackCard(beatId, "host/follow-cta")
                }
            },
            enabled = selectedCue != null,
            modifier = Modifier.testTag("stack-card"),
        ) { Text("Apilar tarjeta") }
        OutlinedButton(
            onClick = {
                holder.state.selectedBeatId?.let { beatId ->
                    holder.state = holder.state.unstackCard(beatId, "host/follow-cta")
                }
            },
            enabled = selectedCue != null && selectedCue.stack.isNotEmpty(),
            modifier = Modifier.testTag("unstack-card"),
        ) { Text("Quitar pila") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                holder.state.selectedBeatId?.let { beatId ->
                    holder.state =
                        if (selectedCue?.onScreen == null) {
                            holder.state.showCue(beatId)
                        } else {
                            holder.state.hideCue(beatId)
                        }
                }
            },
            enabled = selectedCue != null,
            modifier = Modifier.testTag("toggle-cue"),
        ) { Text(if (selectedCue?.onScreen == null) "Mostrar" else "Ocultar") }
        OutlinedButton(
            onClick = {
                holder.state.selectedBeatId?.let { beatId ->
                    holder.state = holder.state.duplicateCue(beatId)
                }
            },
            enabled = selectedCue != null,
            modifier = Modifier.testTag("duplicate-cue"),
        ) { Text("Duplicar") }
        OutlinedButton(
            onClick = {
                holder.state.selectedBeatId?.let { beatId ->
                    holder.state = holder.state.deleteCue(beatId)
                }
            },
            enabled = selectedCue != null,
            modifier = Modifier.testTag("delete-cue"),
        ) { Text("Eliminar") }
    }
}

/**
 * Style fields with genuine Material selection controls:
 * single-choice filter chips for the platform safe zones
 * and a switch list item for the soundtrack band.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StyleFields(
    holder: EditorShellState,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        PlatformChips(holder)
        HorizontalDivider()
        Text("Banda sonora", style = MaterialTheme.typography.titleMedium)
        ListItem(
            headlineContent = { Text("Música de fondo") },
            supportingContent = {
                Text(
                    when (holder.state.bandStyle) {
                        "percusion" -> "Percusión"
                        "pad" -> "Ambiente"
                        "piano" -> "Piano"
                        "pulse" -> "Pulso"
                        else -> holder.state.bandStyle.replaceFirstChar { it.uppercase() }
                    },
                )
            },
            trailingContent = {
                Switch(
                    checked = holder.state.bandEnabled,
                    onCheckedChange = { holder.state = holder.state.toggleBand(it) },
                    modifier = Modifier.testTag("band-toggle"),
                )
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Platform safe-zone choices as single-choice filter chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformChips(holder: EditorShellState) {
    Text("Plataforma", style = MaterialTheme.typography.titleMedium)
    val platforms =
        listOf(
            "off" to "Ninguna",
            "tiktok" to "TikTok",
            "reels" to "Reels",
            "shorts" to "Shorts",
        )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        platforms.forEach { (value, label) ->
            FilterChip(
                selected = holder.state.platform == value,
                onClick = { holder.state = holder.state.setPlatform(value) },
                label = { Text(label, maxLines = 1) },
                leadingIcon =
                    if (holder.state.platform == value) {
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
                modifier = Modifier.testTag("platform-$value"),
            )
        }
    }
}

/** Project switcher as filter chips in a scrolling row. */
@Composable
internal fun ProjectStrip(holder: EditorShellState) {
    if (holder.projects.isNotEmpty()) {
        // Row (not LazyRow): a lazy container inside the editor's
        // verticalScroll column receives infinite height and
        // crashes measure - the same nested-scroll class of bug
        // as the preview cards. Project counts are small.
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
        ) {
            holder.projects.forEach { project ->
                val selected = holder.state.project?.id == project.id
                FilterChip(
                    selected = selected,
                    onClick = { holder.loadProject(project, holder.scope) },
                    label = { Text(project.name) },
                    leadingIcon =
                        if (selected) {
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
}

/** Selected cue editor inside a real Material card. */
@Composable
internal fun SelectedCueCard(holder: EditorShellState) {
    val cue = holder.selectedCue
    Card(
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    StudioIcons.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    "Escena seleccionada",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (cue != null) {
                Text(
                    cue.onText,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                )
            } else {
                Text(
                    "Sin escena seleccionada",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            CueEditorContent(holder)
        }
    }
}
