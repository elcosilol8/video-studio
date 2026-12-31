package com.rotalex.videostudio.shared

import com.rotalex.videostudio.core.domain.SceneCue
import com.rotalex.videostudio.core.domain.StudioProject

/**
 * Sample content rendered while no server is connected. Every
 * item is visibly badged "Ejemplo" in the UI and replaced
 * wholesale by real server data on connect; sample edits are
 * local-only and never sent anywhere.
 */
object StudioSampleData {
    /** Badge text shown on every sample item. */
    const val BADGE: String = "Ejemplo"

    /** Banner explaining placeholder mode in every section. */
    const val BANNER: String =
        "Estás viendo datos de ejemplo porque no hay servidor conectado. " +
            "Podés recorrer toda la app; al conectar, tus datos reales reemplazan estos."

    private fun cue(
        beatId: String,
        screen: String,
        text: String,
        start: Int,
        end: Int,
    ): SceneCue =
        SceneCue(
            beatId = beatId,
            onScreen = screen,
            onText = text,
            startFrame = start,
            endFrame = end,
        )

    /** The sample project opened in the placeholder editor. */
    val editorProject: StudioProject =
        StudioProject(
            id = "ejemplo-editor",
            name = "Ejemplo · Hook en 3 segundos",
            account = "estoico_diario",
            cues =
                listOf(
                    cue("hook", "text/keyword-pop", "DEJÁ DE POSTERGAR", start = 0, end = 89),
                    cue("problema", "narrative/definition-card", "No es falta de tiempo", start = 90, end = 209),
                    cue("giro", "text/keyword-pop", "Es falta de un primer paso", start = 210, end = 359),
                    cue("accion", "narrative/definition-card", "Dos minutos. Ahora.", start = 360, end = 479),
                    cue("cta", "host/follow-cta", "Seguime para el día 2", start = 480, end = 599),
                ),
        )

    /** Sample projects for the placeholder project grid. */
    val projects: List<StudioProject> =
        listOf(
            editorProject,
            StudioProject(
                id = "ejemplo-finanzas",
                name = "Ejemplo · Interés compuesto",
                account = "riqueza_mental",
                cues =
                    listOf(
                        cue("hook", "text/keyword-pop", "EL 92% PIERDE", start = 0, end = 59),
                        cue("dato", "narrative/definition-card", "No es capacidad", start = 60, end = 179),
                        cue("cta", "host/follow-cta", "Guardalo", start = 180, end = 299),
                    ),
            ),
            StudioProject(
                id = "ejemplo-habitos",
                name = "Ejemplo · Hábito mínimo",
                account = "estoico_diario",
                cues =
                    listOf(
                        cue("hook", "text/keyword-pop", "UNA PÁGINA", start = 0, end = 89),
                        cue("regla", "narrative/definition-card", "Nunca cero", start = 90, end = 269),
                    ),
            ),
            StudioProject(
                id = "ejemplo-historia",
                name = "Ejemplo · Dato histórico",
                account = "riqueza_mental",
                cues =
                    listOf(
                        cue("hook", "text/keyword-pop", "EN 1969…", start = 0, end = 119),
                        cue("cierre", "host/follow-cta", "Parte 2 mañana", start = 120, end = 299),
                    ),
            ),
        )

    /** Sample render jobs covering every status the UI renders. */
    val jobs: List<StudioJobDto> =
        listOf(
            StudioJobDto(
                id = "ejemplo-job-1",
                slug = "ejemplo-hook-3-segundos",
                status = StudioJobDto.STATUS_RUNNING,
                progress = RUNNING_PROGRESS,
                message = "Renderizando frames (ejemplo)",
                themeAccount = "estoico_diario",
            ),
            StudioJobDto(
                id = "ejemplo-job-2",
                slug = "ejemplo-interes-compuesto",
                status = StudioJobDto.STATUS_QUEUED,
                message = "En cola (ejemplo)",
                themeAccount = "riqueza_mental",
            ),
            StudioJobDto(
                id = "ejemplo-job-3",
                slug = "ejemplo-habito-minimo",
                status = StudioJobDto.STATUS_DONE,
                progress = 1.0,
                message = "Listo (ejemplo)",
                artifacts = listOf("ejemplo-habito-minimo.mp4"),
                themeAccount = "estoico_diario",
            ),
            StudioJobDto(
                id = "ejemplo-job-4",
                slug = "ejemplo-dato-historico",
                status = StudioJobDto.STATUS_FAILED,
                progress = FAILED_PROGRESS,
                message = "Falló (ejemplo)",
                error = "Error de ejemplo: así se ve un job fallido.",
                themeAccount = "riqueza_mental",
            ),
        )

    private const val RUNNING_PROGRESS: Double = 0.62
    private const val FAILED_PROGRESS: Double = 0.31
}
