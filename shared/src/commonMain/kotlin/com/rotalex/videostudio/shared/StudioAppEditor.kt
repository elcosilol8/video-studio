package com.rotalex.videostudio.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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

private const val EDITOR_TWO_PANE_MIN_DP: Int = 900
private const val EDITOR_SIDE_PANE_DP: Int = 360
private const val PERCENT: Int = 100

/**
 * Editor section. Connected: the full shared editor against the
 * server. Offline: the same editor surface over the sample
 * project — preview, timeline, cue selection and local text
 * edits all work; only save/render (server actions) are
 * disabled, with the reason and connect CTA visible.
 */
@Composable
internal fun EditorSection(state: StudioAppState) {
    if (state.phase.serverActionsEnabled) {
        key(state.connection, state.openedProject?.id, state.editorEpoch) {
            StudioEditorShell(
                apiClient = state.client,
                config =
                    StudioEditorShellConfig(
                        initialState =
                            state.openedProject?.let { StudioState().load(it) }
                                ?: state.config.initialEditorState,
                        loadOnStart = true,
                        bundledAccounts = state.config.bundledAccounts,
                        localThemeRoles = state.config.localThemeRoles,
                    ),
            )
        }
    } else {
        PlaceholderEditor(state)
    }
}

@Composable
private fun PlaceholderEditor(state: StudioAppState) {
    val project = state.openedProject ?: StudioSampleData.editorProject
    var editor by remember(project.id, state.editorEpoch) {
        mutableStateOf(StudioState().load(project))
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag("placeholder-editor")) {
        if (maxWidth.value.toInt() >= EDITOR_TWO_PANE_MIN_DP) {
            Row(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    PlaceholderBanner(state)
                    StageAndTransport(editor) { editor = it }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier =
                        Modifier
                            .width(EDITOR_SIDE_PANE_DP.dp)
                            .padding(start = 16.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    CuePanel(state, editor) { editor = it }
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
            ) {
                PlaceholderBanner(state)
                StageAndTransport(editor) { editor = it }
                CuePanel(state, editor) { editor = it }
            }
        }
    }
}

@Composable
private fun StageAndTransport(
    editor: StudioState,
    onChange: (StudioState) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            editor.project?.name ?: "Editor",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        SampleBadge()
    }
    ZoomedStagePreview(
        state = editor,
        themeAccount = editor.themeAccount ?: "estoico_diario",
        themeRoles = emptyMap(),
        modifier = Modifier.fillMaxWidth().testTag("editor-stage"),
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Frame " + editor.playheadFrame,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("playhead-label"),
        )
        OutlinedButton(onClick = { onChange(editor.zoomOut()) }) { Text("Zoom −") }
        Text((editor.zoom * PERCENT).toInt().toString() + "%")
        OutlinedButton(onClick = { onChange(editor.zoomIn()) }) { Text("Zoom +") }
        OutlinedButton(
            onClick = { onChange(editor.undo()) },
            enabled = editor.undoStack.isNotEmpty(),
        ) { Text("Deshacer") }
    }
    StudioTimeline(
        state = editor,
        onStateChange = onChange,
        modifier = Modifier.fillMaxWidth().testTag("timeline"),
    )
}

@Composable
private fun CuePanel(
    state: StudioAppState,
    editor: StudioState,
    onChange: (StudioState) -> Unit,
) {
    Text("Cues", style = MaterialTheme.typography.titleMedium)
    editor.project?.cues.orEmpty().forEach { cue ->
        val selected = cue.beatId == editor.selectedBeatId
        val onSelect = { onChange(editor.selectCue(cue.beatId).setPlayhead(cue.startFrame)) }
        val label = cue.beatId + ": " + cue.onText
        if (selected) {
            Button(
                onClick = onSelect,
                modifier = Modifier.fillMaxWidth().testTag("cue-" + cue.beatId),
            ) { Text(label, maxLines = 1) }
        } else {
            OutlinedButton(
                onClick = onSelect,
                modifier = Modifier.fillMaxWidth().testTag("cue-" + cue.beatId),
            ) { Text(label, maxLines = 1) }
        }
    }
    SelectedCueEditor(editor, onChange)
    ServerActionCard(state)
}

@Composable
private fun SelectedCueEditor(
    editor: StudioState,
    onChange: (StudioState) -> Unit,
) {
    val cue = editor.project?.cues?.firstOrNull { it.beatId == editor.selectedBeatId }
    var draft by remember(cue?.beatId, cue?.onText) { mutableStateOf(cue?.onText.orEmpty()) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp),
        ) {
            Text(
                "Cue seleccionado" + (cue?.beatId?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.labelMedium,
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Texto en pantalla (edición local de ejemplo)") },
                modifier = Modifier.fillMaxWidth().testTag("cue-text"),
            )
            Button(
                onClick = {
                    cue?.let { onChange(editor.editCueText(it.beatId, draft)) }
                },
                enabled = cue != null && draft != cue.onText,
                modifier = Modifier.testTag("apply-text"),
            ) { Text("Aplicar texto") }
        }
    }
}

@Composable
private fun ServerActionCard(state: StudioAppState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp),
        ) {
            Text("Guardar y renderizar", style = MaterialTheme.typography.titleMedium)
            Text(
                "Tus ediciones de ejemplo son locales y no se envían a ningún servidor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier =
                        Modifier
                            .testTag("save-disabled")
                            .semantics {
                                contentDescription =
                                    "Guardar. " + (state.phase.disabledReason() ?: "")
                            },
                ) { Text("Guardar") }
                OutlinedButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.testTag("render-disabled"),
                ) { Text("Renderizar") }
            }
            DisabledReasonText(state)
            Button(
                onClick = { state.section = StudioSection.Settings },
                modifier = Modifier.testTag("editor-connect"),
            ) { Text("Conectar servidor") }
        }
    }
}
