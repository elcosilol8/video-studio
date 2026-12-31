package com.rotalex.videostudio.shared

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rotalex.videostudio.core.domain.StudioProject
import com.rotalex.videostudio.core.domain.StudioProjectDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Host-provided wiring for [StudioAppShell]: how to build an API
 * client for a connection, how to persist it, and platform
 * extras (dynamic color schemes on Android, bundled theme packs
 * on desktop). Everything else — navigation, placeholder mode,
 * settings form — is shared.
 */
data class StudioAppConfig(
    val initialConnection: StudioConnection = StudioConnection(),
    val clientFactory: (StudioConnection) -> StudioApiClient,
    val onSaveConnection: (StudioConnection) -> Unit = {},
    val platformHint: String =
        "Servidor local: video-studio serve (http://127.0.0.1:8080). " +
            "Un servidor público va con su URL https.",
    val appVersion: String = "0.5.0-SNAPSHOT",
    val bundledAccounts: List<String> = listOf("estoico_diario"),
    val localThemeRoles: ((String) -> Map<String, String>)? = null,
    val loadOnStart: Boolean = true,
    val initialEditorState: StudioState = StudioState(),
    val lightScheme: ColorScheme? = null,
    val darkScheme: ColorScheme? = null,
)

/**
 * Mutable shell state: connection phase, real server data (empty
 * until connected, when it replaces the sample data wholesale),
 * navigation and appearance. Probe failures never clear the UI:
 * they flip the phase and the placeholder stays on screen.
 */
internal class StudioAppState(
    val config: StudioAppConfig,
    private val scope: CoroutineScope,
) {
    var connection by mutableStateOf(config.initialConnection.normalized())
    var phase by mutableStateOf<StudioConnectionPhase>(
        if (config.loadOnStart) {
            StudioConnectionPhase.Checking
        } else {
            StudioConnectionPhase.Offline("conexión no probada todavía")
        },
    )
    var section by mutableStateOf(StudioSection.Projects)
    var themeMode by mutableStateOf(StudioThemeMode.System)
    var realProjects by mutableStateOf<List<StudioProject>>(emptyList())
    var realJobs by mutableStateOf<List<StudioJobDto>>(emptyList())
    var notice by mutableStateOf<String?>(null)
    var openedProject by mutableStateOf<StudioProject?>(null)
    var editorEpoch by mutableStateOf(0)

    private var cachedClient: Pair<StudioConnection, StudioApiClient>? = null

    val client: StudioApiClient
        get() {
            val cached = cachedClient
            if (cached != null && cached.first == connection) return cached.second
            val created = config.clientFactory(connection)
            cachedClient = connection to created
            return created
        }

    val projects: List<StudioProject>
        get() = if (phase.showsPlaceholder) StudioSampleData.projects else realProjects

    val jobs: List<StudioJobDto>
        get() = if (phase.showsPlaceholder) StudioSampleData.jobs else realJobs

    /** Probes the current connection and loads real data on success. */
    fun refresh() {
        val target = connection
        phase = StudioConnectionPhase.Checking
        scope.launch {
            val api = config.clientFactory(target)
            runCatching { api.listProjects() }
                .onSuccess { loaded ->
                    if (target != connection) return@onSuccess
                    realProjects = loaded
                    phase = StudioConnectionPhase.Connected
                    notice = null
                    realJobs = runCatching { api.listJobs() }.getOrDefault(emptyList())
                }.onFailure { error ->
                    if (target != connection) return@onFailure
                    realProjects = emptyList()
                    realJobs = emptyList()
                    phase = connectionPhaseForFailure(error)
                }
        }
    }

    /** Saves [saved] through the host store and reconnects. */
    fun saveAndConnect(saved: StudioConnection) {
        connection = saved.normalized()
        config.onSaveConnection(connection)
        openedProject = null
        refresh()
    }

    /** Opens [project] in the editor section (sample or real). */
    fun openProject(project: StudioProject) {
        openedProject = project
        editorEpoch += 1
        section = StudioSection.Editor
    }

    /** Creates a project on the server, then refreshes the grid. */
    fun createProject(name: String) {
        scope.launch {
            runCatching {
                client.createProject(
                    StudioProjectDraft(
                        name = name,
                        account = config.bundledAccounts.firstOrNull() ?: "estoico_diario",
                    ),
                )
            }.onSuccess { created ->
                notice = "Proyecto creado: ${created.name}"
                refresh()
            }.onFailure { error -> notice = "No se pudo crear: ${error.message}" }
        }
    }

    /** Deletes a real project on the server, then refreshes. */
    fun deleteProject(project: StudioProject) {
        scope.launch {
            runCatching { client.deleteProject(project.id) }
                .onSuccess {
                    notice = "Proyecto eliminado: ${project.name}"
                    refresh()
                }.onFailure { error -> notice = "No se pudo eliminar: ${error.message}" }
        }
    }

    /** Cancels a real render job, then refreshes the job list. */
    fun cancelJob(job: StudioJobDto) {
        scope.launch {
            runCatching { client.cancelJob(job.id) }
                .onSuccess {
                    notice = "Job cancelado: ${job.slug}"
                    refresh()
                }.onFailure { error -> notice = "No se pudo cancelar: ${error.message}" }
        }
    }
}
