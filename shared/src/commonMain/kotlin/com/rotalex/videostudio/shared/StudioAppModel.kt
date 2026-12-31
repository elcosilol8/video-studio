package com.rotalex.videostudio.shared

/** Top-level destinations of the redesigned app shell. */
enum class StudioSection(
    val label: String,
    val description: String,
    val glyph: String,
) {
    Projects("Proyectos", "Proyectos del servidor o de ejemplo", "▦"),
    Editor("Editor", "Editor de cues, timeline y preview 9:16", "▶"),
    Jobs("Jobs", "Trabajos de render y su progreso", "☰"),
    Settings("Ajustes", "Conexión al servidor y apariencia", "⚙"),
    About("Acerca de", "Información de la app y del servidor", "ⓘ"),
}

/** Adaptive window classes driving the shell navigation chrome. */
enum class StudioWindowClass { Compact, Medium, Expanded }

private const val MEDIUM_MIN_WIDTH_DP: Int = 600
private const val EXPANDED_MIN_WIDTH_DP: Int = 1100

/** Window class for an available width in dp (M3 breakpoints). */
fun studioWindowClass(widthDp: Int): StudioWindowClass =
    when {
        widthDp >= EXPANDED_MIN_WIDTH_DP -> StudioWindowClass.Expanded
        widthDp >= MEDIUM_MIN_WIDTH_DP -> StudioWindowClass.Medium
        else -> StudioWindowClass.Compact
    }

/**
 * Connection phase of the app shell. Every phase except
 * [Connected] renders the complete placeholder UI with sample
 * data clearly marked as example data: the app never opens on
 * an empty or half-broken error screen.
 */
sealed interface StudioConnectionPhase {
    /** First probe in flight; placeholder is already visible. */
    data object Checking : StudioConnectionPhase

    /** Server answered with the token; real data replaces sample. */
    data object Connected : StudioConnectionPhase

    /** Server unreachable; [reason] is shown verbatim in the UI. */
    data class Offline(
        val reason: String,
    ) : StudioConnectionPhase

    /** Server reachable but rejected the token (HTTP 401). */
    data object Unauthorized : StudioConnectionPhase
}

/** True while sample data must be shown instead of server data. */
val StudioConnectionPhase.showsPlaceholder: Boolean
    get() = this !is StudioConnectionPhase.Connected

/** True only when server-backed actions may run. */
val StudioConnectionPhase.serverActionsEnabled: Boolean
    get() = this is StudioConnectionPhase.Connected

/** Short status label for the top bar / navigation drawer. */
fun StudioConnectionPhase.statusLabel(): String =
    when (this) {
        StudioConnectionPhase.Checking -> "Probando conexión…"
        StudioConnectionPhase.Connected -> "Conectado"
        is StudioConnectionPhase.Offline -> "Sin servidor · datos de ejemplo"
        StudioConnectionPhase.Unauthorized -> "Token rechazado · datos de ejemplo"
    }

/** Visible reason a server-backed action is disabled, or null. */
fun StudioConnectionPhase.disabledReason(): String? =
    when (this) {
        StudioConnectionPhase.Connected -> {
            null
        }

        StudioConnectionPhase.Checking -> {
            "Esperando la respuesta del servidor."
        }

        is StudioConnectionPhase.Offline -> {
            "Requiere servidor: $reason Conectá en Ajustes."
        }

        StudioConnectionPhase.Unauthorized -> {
            "Requiere servidor: el token fue rechazado. Revisalo en Ajustes."
        }
    }

/** Maps a failed probe to its phase; 401 is its own state. */
fun connectionPhaseForFailure(error: Throwable): StudioConnectionPhase =
    if (error is StudioApiException && error.status == HTTP_UNAUTHORIZED) {
        StudioConnectionPhase.Unauthorized
    } else {
        StudioConnectionPhase.Offline(
            error.message?.takeIf { it.isNotBlank() } ?: "sin respuesta del servidor",
        )
    }

private const val HTTP_UNAUTHORIZED: Int = 401

/** Appearance choice persisted by the shell for the session. */
enum class StudioThemeMode(
    val label: String,
) {
    System("Sistema"),
    Light("Claro"),
    Dark("Oscuro"),
}

/** Resolves the effective dark flag for a [StudioThemeMode]. */
fun StudioThemeMode.isDark(systemDark: Boolean): Boolean =
    when (this) {
        StudioThemeMode.System -> systemDark
        StudioThemeMode.Light -> false
        StudioThemeMode.Dark -> true
    }
