package com.rotalex.videostudio.core.engine.factory

/** A starter template definition shipped with the factory catalog. */
data class StarterTemplate(
    val slug: String,
    val name: String,
    val category: TemplateCategory,
    val description: String,
    val sceneGraphRef: String,
    val parameters: List<TemplateParameter>,
) {
    fun schema(): ParameterSchema = ParameterSchema(parameters)
    fun materialize(
        ids: IdFactory, accountId: String, ownerUserId: String, nowEpochSec: Long,
    ): Pair<CatalogTemplate, TemplateVersion> {
        val template = CatalogTemplate(
            id = ids.next(IdKind.TEMPLATE), accountId = accountId,
            name = name, slug = slug, description = description,
            category = category, status = TemplateStatus.PUBLISHED,
            visibility = TemplateVisibility.ACCOUNT,
            ownerUserId = ownerUserId,
            createdAtEpochSec = nowEpochSec, updatedAtEpochSec = nowEpochSec,
        )
        val version = TemplateVersion(
            id = ids.next(IdKind.TEMPLATE_VERSION), templateId = template.id,
            major = 1, minor = 0, patch = 0, schema = schema(),
            sceneGraphRef = sceneGraphRef, changelog = "starter template",
            createdByUserId = ownerUserId, createdAtEpochSec = nowEpochSec,
        )
        return template.copy(
            currentVersionId = version.id, versionCount = 1,
        ) to version
    }
}

object StarterTemplates {
    val ALL: List<StarterTemplate> = listOf(
        StarterTemplate(
            slug = "hook-question", name = "Hook: pregunta",
            category = TemplateCategory.EDUCATION,
            description = "Abre con una pregunta que el espectador ya se hizo.",
            sceneGraphRef = "starter/hook-question.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "hook-myth", name = "Hook: mito vs realidad",
            category = TemplateCategory.EDUCATION,
            description = "Mito común contra evidencia, en dos golpes.",
            sceneGraphRef = "starter/hook-myth.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "hook-number", name = "Hook: número sorprendente",
            category = TemplateCategory.DATA_VIZ,
            description = "Un dato grande primero, explicación después.",
            sceneGraphRef = "starter/hook-number.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "pas-story", name = "Mini-historia PAS",
            category = TemplateCategory.STORY,
            description = "Problema, agitación, solución en 45 segundos.",
            sceneGraphRef = "starter/pas-story.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "three-tips", name = "Tres consejos",
            category = TemplateCategory.TUTORIAL,
            description = "Tres consejos numerados con cierre accionable.",
            sceneGraphRef = "starter/three-tips.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "step-by-step", name = "Paso a paso",
            category = TemplateCategory.TUTORIAL,
            description = "Procedimiento en pasos con progreso visible.",
            sceneGraphRef = "starter/step-by-step.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "before-after", name = "Antes / después",
            category = TemplateCategory.MARKETING,
            description = "Transformación con corte limpio al medio.",
            sceneGraphRef = "starter/before-after.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "product-launch", name = "Lanzamiento de producto",
            category = TemplateCategory.PRODUCT,
            description = "Problema, producto, beneficio, llamado.",
            sceneGraphRef = "starter/product-launch.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "testimonial-card", name = "Testimonio",
            category = TemplateCategory.MARKETING,
            description = "Cita de cliente con foto y resultado.",
            sceneGraphRef = "starter/testimonial-card.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "quote-card", name = "Cita célebre",
            category = TemplateCategory.SOCIAL,
            description = "Cita tipográfica con atribución.",
            sceneGraphRef = "starter/quote-card.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "countdown-list", name = "Cuenta regresiva",
            category = TemplateCategory.SOCIAL,
            description = "Top N en orden inverso para retener.",
            sceneGraphRef = "starter/countdown-list.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "quiz", name = "Quiz interactivo",
            category = TemplateCategory.EDUCATION,
            description = "Pregunta, pausa, respuesta con explicación.",
            sceneGraphRef = "starter/quiz.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "true-false", name = "Verdadero o falso",
            category = TemplateCategory.EDUCATION,
            description = "Afirmación, voto mental, veredicto.",
            sceneGraphRef = "starter/true-false.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "chart-race", name = "Carrera de barras",
            category = TemplateCategory.DATA_VIZ,
            description = "Barras animadas compitiendo en el tiempo.",
            sceneGraphRef = "starter/chart-race.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "line-chart-story", name = "Gráfico de líneas narrado",
            category = TemplateCategory.DATA_VIZ,
            description = "Una serie, tres momentos anotados.",
            sceneGraphRef = "starter/line-chart-story.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "map-highlight", name = "Mapa destacado",
            category = TemplateCategory.NEWS,
            description = "Zoom a una región con dato clave.",
            sceneGraphRef = "starter/map-highlight.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "timeline-events", name = "Línea de tiempo",
            category = TemplateCategory.NEWS,
            description = "Eventos cronológicos con hitos.",
            sceneGraphRef = "starter/timeline-events.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "breaking-news", name = "Último momento",
            category = TemplateCategory.NEWS,
            description = "Titular urgente con contexto mínimo.",
            sceneGraphRef = "starter/breaking-news.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "podcast-clip", name = "Clip de podcast",
            category = TemplateCategory.PODCAST,
            description = "Audiograma con subtítulos karaoke.",
            sceneGraphRef = "starter/podcast-clip.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "podcast-quote", name = "Frase de podcast",
            category = TemplateCategory.PODCAST,
            description = "La mejor frase del episodio, tipográfica.",
            sceneGraphRef = "starter/podcast-quote.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "music-lyric", name = "Letra sincronizada",
            category = TemplateCategory.MUSIC,
            description = "Versos al ritmo con fondo procedural.",
            sceneGraphRef = "starter/music-lyric.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "album-announce", name = "Anuncio de álbum",
            category = TemplateCategory.MUSIC,
            description = "Portada, fecha, plataformas.",
            sceneGraphRef = "starter/album-announce.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "meme-reaction", name = "Reacción meme",
            category = TemplateCategory.MEME,
            description = "Setup textual y remate visual.",
            sceneGraphRef = "starter/meme-reaction.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "meme-list", name = "Lista meme",
            category = TemplateCategory.MEME,
            description = "Tipos de personas, formato lista.",
            sceneGraphRef = "starter/meme-list.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "announcement-date", name = "Anuncio con fecha",
            category = TemplateCategory.ANNOUNCEMENT,
            description = "Qué, cuándo, dónde, en ese orden.",
            sceneGraphRef = "starter/announcement-date.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "event-invite", name = "Invitación a evento",
            category = TemplateCategory.ANNOUNCEMENT,
            description = "Evento con cuenta regresiva.",
            sceneGraphRef = "starter/event-invite.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "sale-offer", name = "Oferta con descuento",
            category = TemplateCategory.MARKETING,
            description = "Precio tachado, nuevo precio, urgencia honesta.",
            sceneGraphRef = "starter/sale-offer.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "comparison-table", name = "Comparativa",
            category = TemplateCategory.PRODUCT,
            description = "Dos opciones frente a frente por criterio.",
            sceneGraphRef = "starter/comparison-table.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "feature-tour", name = "Tour de funciones",
            category = TemplateCategory.PRODUCT,
            description = "Funciones una por escena con zoom.",
            sceneGraphRef = "starter/feature-tour.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "faq-answer", name = "Pregunta frecuente",
            category = TemplateCategory.TUTORIAL,
            description = "Una pregunta, una respuesta completa.",
            sceneGraphRef = "starter/faq-answer.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "mistake-fix", name = "Error común y arreglo",
            category = TemplateCategory.TUTORIAL,
            description = "El error primero, el arreglo después.",
            sceneGraphRef = "starter/mistake-fix.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "checklist", name = "Checklist accionable",
            category = TemplateCategory.EDUCATION,
            description = "Ítems que se tildan al avanzar.",
            sceneGraphRef = "starter/checklist.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "habit-streak", name = "Racha de hábito",
            category = TemplateCategory.SOCIAL,
            description = "Día N de un reto, progreso acumulado.",
            sceneGraphRef = "starter/habit-streak.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "book-summary", name = "Resumen de libro",
            category = TemplateCategory.EDUCATION,
            description = "Idea central y tres aplicaciones.",
            sceneGraphRef = "starter/book-summary.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "code-tip", name = "Tip de código",
            category = TemplateCategory.TUTORIAL,
            description = "Snippet antes/después con resaltado.",
            sceneGraphRef = "starter/code-tip.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "dev-log", name = "Diario de desarrollo",
            category = TemplateCategory.STORY,
            description = "Qué construí hoy, en 30 segundos.",
            sceneGraphRef = "starter/dev-log.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "release-notes", name = "Notas de versión",
            category = TemplateCategory.PRODUCT,
            description = "Novedades de la versión, una por tarjeta.",
            sceneGraphRef = "starter/release-notes.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "stat-of-day", name = "Dato del día",
            category = TemplateCategory.DATA_VIZ,
            description = "Un estadístico con fuente citada.",
            sceneGraphRef = "starter/stat-of-day.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "word-of-day", name = "Palabra del día",
            category = TemplateCategory.EDUCATION,
            description = "Definición, ejemplo, uso correcto.",
            sceneGraphRef = "starter/word-of-day.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "history-today", name = "Un día como hoy",
            category = TemplateCategory.NEWS,
            description = "Hecho histórico con fecha y contexto.",
            sceneGraphRef = "starter/history-today.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "recipe-steps", name = "Receta en pasos",
            category = TemplateCategory.TUTORIAL,
            description = "Ingredientes y pasos con tiempos.",
            sceneGraphRef = "starter/recipe-steps.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "workout-move", name = "Ejercicio guiado",
            category = TemplateCategory.TUTORIAL,
            description = "Movimiento con series y descanso.",
            sceneGraphRef = "starter/workout-move.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "meditation-breath", name = "Respiración guiada",
            category = TemplateCategory.STORY,
            description = "Círculo que respira al ritmo indicado.",
            sceneGraphRef = "starter/meditation-breath.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "gratitude-note", name = "Nota de gratitud",
            category = TemplateCategory.STORY,
            description = "Mensaje personal con fondo cálido.",
            sceneGraphRef = "starter/gratitude-note.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "birthday-card", name = "Tarjeta de cumpleaños",
            category = TemplateCategory.ANNOUNCEMENT,
            description = "Saludo con nombre y fecha.",
            sceneGraphRef = "starter/birthday-card.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "thank-you", name = "Agradecimiento",
            category = TemplateCategory.SOCIAL,
            description = "Gracias con motivo concreto.",
            sceneGraphRef = "starter/thank-you.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "year-recap", name = "Resumen del año",
            category = TemplateCategory.STORY,
            description = "Doce meses, doce momentos.",
            sceneGraphRef = "starter/year-recap.scene",
            parameters = CommonParameters.standardSet(),
        ),
        StarterTemplate(
            slug = "goal-progress", name = "Progreso de objetivo",
            category = TemplateCategory.DATA_VIZ,
            description = "Meta, avance y fecha estimada.",
            sceneGraphRef = "starter/goal-progress.scene",
            parameters = CommonParameters.standardSet(),
        ),
    )

    fun bySlug(slug: String): StarterTemplate? = ALL.firstOrNull { it.slug == slug }
    fun byCategory(category: TemplateCategory): List<StarterTemplate> =
        ALL.filter { it.category == category }
    fun categories(): Map<TemplateCategory, Int> =
        ALL.groupingBy { it.category }.eachCount()
    fun search(query: String): List<StarterTemplate> {
        val tokens = TextRules.tokenize(query)
        if (tokens.isEmpty()) return ALL
        return ALL.filter { starter ->
            val haystack = TextRules.tokenize(
                starter.name + " " + starter.description + " " + starter.slug,
            ).toSet()
            tokens.all { token -> haystack.any { it.startsWith(token) } }
        }
    }
}
