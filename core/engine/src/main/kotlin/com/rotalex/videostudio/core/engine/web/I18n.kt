package com.rotalex.videostudio.core.engine.web

/** UI strings + locale formatting (#91). Spanish first (Jessica's locale),
 *  English fallback; missing keys are a test failure, not a runtime surprise. */
object Messages {
    val ES: Map<String, String> =
        mapOf(
            "app.name" to "Video Studio",
            "nav.projects" to "Proyectos",
            "nav.videos" to "Videos",
            "nav.assets" to "Recursos",
            "nav.templates" to "Plantillas",
            "nav.presets" to "Presets",
            "nav.renders" to "Renders",
            "nav.members" to "Miembros",
            "nav.settings" to "Ajustes",
            "nav.account" to "Cuenta",
            "action.create" to "Crear",
            "action.save" to "Guardar",
            "action.cancel" to "Cancelar",
            "action.delete" to "Eliminar",
            "action.duplicate" to "Duplicar",
            "action.rename" to "Renombrar",
            "action.export" to "Exportar",
            "action.render" to "Renderizar",
            "action.import" to "Importar",
            "action.search" to "Buscar",
            "action.undo" to "Deshacer",
            "action.redo" to "Rehacer",
            "action.close" to "Cerrar",
            "action.confirm" to "Confirmar",
            "action.retry" to "Reintentar",
            "action.download" to "Descargar",
            "action.share" to "Compartir",
            "action.archive" to "Archivar",
            "action.restore" to "Restaurar",
            "action.invite" to "Invitar",
            "auth.login" to "Iniciar sesión",
            "auth.logout" to "Cerrar sesión",
            "auth.register" to "Crear cuenta",
            "auth.email" to "Correo",
            "auth.password" to "Contraseña",
            "auth.forgot" to "Olvidé mi contraseña",
            "auth.invalid" to "Correo o contraseña incorrectos",
            "auth.locked" to "Demasiados intentos. Esperá {seconds} segundos.",
            "project.new" to "Proyecto nuevo",
            "project.name" to "Nombre del proyecto",
            "project.empty" to "Todavía no hay proyectos",
            "project.videos" to "{count} videos",
            "video.new" to "Video nuevo",
            "video.title" to "Título",
            "video.empty" to "Todavía no hay videos",
            "video.duration" to "Duración",
            "video.status.draft" to "Borrador",
            "video.status.ready" to "Listo",
            "video.status.rendering" to "Renderizando",
            "video.status.rendered" to "Renderizado",
            "video.status.failed" to "Falló",
            "video.status.published" to "Publicado",
            "video.status.archived" to "Archivado",
            "render.queued" to "En cola",
            "render.preparing" to "Preparando",
            "render.encoding" to "Codificando",
            "render.done" to "Render listo",
            "render.failed" to "El render falló",
            "render.cancelled" to "Render cancelado",
            "render.progress" to "{percent}% · fotograma {done} de {total}",
            "render.eta" to "Quedan {time}",
            "timeline.track.video" to "Video",
            "timeline.track.audio" to "Audio",
            "timeline.track.text" to "Texto",
            "timeline.addMarker" to "Añadir marcador",
            "timeline.split" to "Dividir",
            "timeline.rippleDelete" to "Eliminar con ripple",
            "editor.saved" to "Guardado",
            "editor.saving" to "Guardando…",
            "editor.dirty" to "Cambios sin guardar",
            "editor.conflict" to "Otra persona modificó este video",
            "editor.offline" to "Sin conexión. Los cambios se guardan localmente.",
            "editor.reconnected" to "Conexión recuperada",
            "inspector.opacity" to "Opacidad",
            "inspector.position" to "Posición",
            "inspector.scale" to "Escala",
            "inspector.rotation" to "Rotación",
            "inspector.speed" to "Velocidad",
            "inspector.volume" to "Volumen",
            "assets.upload" to "Subir recursos",
            "assets.dropHere" to "Soltá archivos para subirlos",
            "assets.empty" to "No hay recursos que coincidan",
            "assets.selected" to "{count} seleccionados",
            "quota.projects" to "Alcanzaste el límite de proyectos de tu plan",
            "quota.storage" to "Sin espacio de almacenamiento",
            "quota.renders" to "Alcanzaste el límite de renders simultáneos",
            "error.generic" to "Algo salió mal. Reintentá.",
            "error.notFound" to "No encontramos eso",
            "error.forbidden" to "No tenés permiso para eso",
            "error.validation" to "Revisá los campos marcados",
            "error.rateLimited" to "Demasiadas solicitudes. Esperá un momento.",
            "members.role.owner" to "Propietario",
            "members.role.admin" to "Administrador",
            "members.role.editor" to "Editor",
            "members.role.viewer" to "Lector",
            "members.inviteSent" to "Invitación enviada a {email}",
            "captions.title" to "Subtítulos",
            "captions.generate" to "Generar subtítulos",
            "captions.empty" to "Sin subtítulos todavía",
            "preview.play" to "Reproducir",
            "preview.pause" to "Pausar",
            "preview.fullscreen" to "Pantalla completa",
            "shortcuts.title" to "Atajos de teclado",
            "common.loading" to "Cargando…",
            "common.yes" to "Sí",
            "common.no" to "No",
            "common.today" to "Hoy",
            "common.yesterday" to "Ayer",
            "time.secondsAgo" to "hace {count} segundos",
            "time.minutesAgo" to "hace {count} minutos",
            "time.hoursAgo" to "hace {count} horas",
            "time.daysAgo" to "hace {count} días",
            "panel.assets" to "Recursos",
            "panel.effects" to "Efectos",
            "panel.text" to "Texto",
            "panel.audio" to "Audio",
            "panel.inspector" to "Inspector",
            "panel.captions" to "Subtítulos",
            "panel.render" to "Render",
            "panel.history" to "Historial",
            "panel.comments" to "Comentarios",
            "tool.select" to "Seleccionar",
            "tool.blade" to "Cuchilla",
            "tool.hand" to "Mano",
            "tool.text" to "Texto",
            "tool.zoom" to "Zoom",
            "timeline.zoomFit" to "Ajustar zoom",
            "timeline.snap" to "Imán",
            "timeline.addTrack" to "Añadir pista",
            "timeline.lockTrack" to "Bloquear pista",
            "timeline.muteTrack" to "Silenciar pista",
            "clip.split" to "Dividir clip",
            "clip.duplicate" to "Duplicar clip",
            "clip.delete" to "Eliminar clip",
            "clip.speed" to "Velocidad",
            "clip.opacity" to "Opacidad",
            "clip.volume" to "Volumen",
            "render.preset" to "Preset de exportación",
            "render.quality" to "Calidad",
            "render.filename" to "Nombre de archivo",
            "render.queue" to "Cola de renders",
            "render.cancel" to "Cancelar render",
            "share.title" to "Compartir video",
            "share.copyLink" to "Copiar enlace",
            "share.expires" to "El enlace vence en {days} días",
            "share.password" to "Proteger con contraseña",
            "members.invite" to "Invitar miembro",
            "members.role" to "Rol",
            "members.remove" to "Quitar miembro",
            "billing.plan" to "Plan",
            "billing.upgrade" to "Mejorar plan",
            "billing.usage" to "Uso",
            "billing.storage" to "Almacenamiento",
            "settings.profile" to "Perfil",
            "settings.security" to "Seguridad",
            "settings.notifications" to "Notificaciones",
            "settings.appearance" to "Apariencia",
            "settings.language" to "Idioma",
            "settings.theme" to "Tema",
            "settings.theme.dark" to "Oscuro",
            "settings.theme.light" to "Claro",
            "settings.theme.system" to "Sistema",
            "dashboard.recent" to "Recientes",
            "dashboard.views" to "Vistas",
            "dashboard.engagement" to "Interacción",
            "dashboard.retention" to "Retención",
            "calendar.title" to "Calendario de publicación",
            "calendar.schedule" to "Programar",
            "calendar.bestTime" to "Mejor horario sugerido",
            "effects.search" to "Buscar efectos",
            "effects.none" to "Sin efectos en este clip",
            "fonts.search" to "Buscar fuentes",
            "cover.title" to "Portada",
            "cover.generate" to "Generar portada",
            "audio.mixer" to "Mezclador",
            "audio.ducking" to "Ducking automático",
            "audio.beats" to "Grilla de beats",
            "captions.style" to "Estilo de subtítulos",
            "captions.karaoke" to "Karaoke por palabra",
            "presence.editing" to "{name} está editando",
            "presence.online" to "{count} en línea",
            "tour.next" to "Siguiente",
            "tour.skip" to "Saltar tour",
            "tour.done" to "Listo",
            "empty.projects.title" to "Creá tu primer proyecto",
            "empty.videos.title" to "Este proyecto no tiene videos",
            "confirm.deleteProject" to "¿Eliminar este proyecto? Va a la papelera.",
            "confirm.deleteVideo" to "¿Eliminar este video?",
        )
    val EN: Map<String, String> =
        mapOf(
            "app.name" to "Video Studio",
            "nav.projects" to "Projects",
            "nav.videos" to "Videos",
            "nav.assets" to "Assets",
            "nav.templates" to "Templates",
            "nav.presets" to "Presets",
            "nav.renders" to "Renders",
            "nav.members" to "Members",
            "nav.settings" to "Settings",
            "nav.account" to "Account",
            "action.create" to "Create",
            "action.save" to "Save",
            "action.cancel" to "Cancel",
            "action.delete" to "Delete",
            "action.duplicate" to "Duplicate",
            "action.rename" to "Rename",
            "action.export" to "Export",
            "action.render" to "Render",
            "action.import" to "Import",
            "action.search" to "Search",
            "action.undo" to "Undo",
            "action.redo" to "Redo",
            "action.close" to "Close",
            "action.confirm" to "Confirm",
            "action.retry" to "Retry",
            "action.download" to "Download",
            "action.share" to "Share",
            "action.archive" to "Archive",
            "action.restore" to "Restore",
            "action.invite" to "Invite",
            "auth.login" to "Log in",
            "auth.logout" to "Log out",
            "auth.register" to "Create account",
            "auth.email" to "Email",
            "auth.password" to "Password",
            "auth.forgot" to "Forgot password",
            "auth.invalid" to "Incorrect email or password",
            "auth.locked" to "Too many attempts. Wait {seconds} seconds.",
            "project.new" to "New project",
            "project.name" to "Project name",
            "project.empty" to "No projects yet",
            "project.videos" to "{count} videos",
            "video.new" to "New video",
            "video.title" to "Title",
            "video.empty" to "No videos yet",
            "video.duration" to "Duration",
            "video.status.draft" to "Draft",
            "video.status.ready" to "Ready",
            "video.status.rendering" to "Rendering",
            "video.status.rendered" to "Rendered",
            "video.status.failed" to "Failed",
            "video.status.published" to "Published",
            "video.status.archived" to "Archived",
            "render.queued" to "Queued",
            "render.preparing" to "Preparing",
            "render.encoding" to "Encoding",
            "render.done" to "Render done",
            "render.failed" to "Render failed",
            "render.cancelled" to "Render cancelled",
            "render.progress" to "{percent}% · frame {done} of {total}",
            "render.eta" to "{time} left",
            "timeline.track.video" to "Video",
            "timeline.track.audio" to "Audio",
            "timeline.track.text" to "Text",
            "timeline.addMarker" to "Add marker",
            "timeline.split" to "Split",
            "timeline.rippleDelete" to "Ripple delete",
            "editor.saved" to "Saved",
            "editor.saving" to "Saving…",
            "editor.dirty" to "Unsaved changes",
            "editor.conflict" to "Someone else modified this video",
            "editor.offline" to "Offline. Changes are saved locally.",
            "editor.reconnected" to "Back online",
            "inspector.opacity" to "Opacity",
            "inspector.position" to "Position",
            "inspector.scale" to "Scale",
            "inspector.rotation" to "Rotation",
            "inspector.speed" to "Speed",
            "inspector.volume" to "Volume",
            "assets.upload" to "Upload assets",
            "assets.dropHere" to "Drop files to upload",
            "assets.empty" to "No matching assets",
            "assets.selected" to "{count} selected",
            "quota.projects" to "You reached your plan project limit",
            "quota.storage" to "Out of storage",
            "quota.renders" to "Concurrent render limit reached",
            "error.generic" to "Something went wrong. Try again.",
            "error.notFound" to "We could not find that",
            "error.forbidden" to "You do not have permission for that",
            "error.validation" to "Check the highlighted fields",
            "error.rateLimited" to "Too many requests. Wait a moment.",
            "members.role.owner" to "Owner",
            "members.role.admin" to "Admin",
            "members.role.editor" to "Editor",
            "members.role.viewer" to "Viewer",
            "members.inviteSent" to "Invite sent to {email}",
            "captions.title" to "Captions",
            "captions.generate" to "Generate captions",
            "captions.empty" to "No captions yet",
            "preview.play" to "Play",
            "preview.pause" to "Pause",
            "preview.fullscreen" to "Fullscreen",
            "shortcuts.title" to "Keyboard shortcuts",
            "common.loading" to "Loading…",
            "common.yes" to "Yes",
            "common.no" to "No",
            "common.today" to "Today",
            "common.yesterday" to "Yesterday",
            "time.secondsAgo" to "{count} seconds ago",
            "time.minutesAgo" to "{count} minutes ago",
            "time.hoursAgo" to "{count} hours ago",
            "time.daysAgo" to "{count} days ago",
            "panel.assets" to "Assets",
            "panel.effects" to "Effects",
            "panel.text" to "Text",
            "panel.audio" to "Audio",
            "panel.inspector" to "Inspector",
            "panel.captions" to "Captions",
            "panel.render" to "Render",
            "panel.history" to "History",
            "panel.comments" to "Comments",
            "tool.select" to "Select",
            "tool.blade" to "Blade",
            "tool.hand" to "Hand",
            "tool.text" to "Text",
            "tool.zoom" to "Zoom",
            "timeline.zoomFit" to "Zoom to fit",
            "timeline.snap" to "Snap",
            "timeline.addTrack" to "Add track",
            "timeline.lockTrack" to "Lock track",
            "timeline.muteTrack" to "Mute track",
            "clip.split" to "Split clip",
            "clip.duplicate" to "Duplicate clip",
            "clip.delete" to "Delete clip",
            "clip.speed" to "Speed",
            "clip.opacity" to "Opacity",
            "clip.volume" to "Volume",
            "render.preset" to "Export preset",
            "render.quality" to "Quality",
            "render.filename" to "File name",
            "render.queue" to "Render queue",
            "render.cancel" to "Cancel render",
            "share.title" to "Share video",
            "share.copyLink" to "Copy link",
            "share.expires" to "Link expires in {days} days",
            "share.password" to "Password protect",
            "members.invite" to "Invite member",
            "members.role" to "Role",
            "members.remove" to "Remove member",
            "billing.plan" to "Plan",
            "billing.upgrade" to "Upgrade plan",
            "billing.usage" to "Usage",
            "billing.storage" to "Storage",
            "settings.profile" to "Profile",
            "settings.security" to "Security",
            "settings.notifications" to "Notifications",
            "settings.appearance" to "Appearance",
            "settings.language" to "Language",
            "settings.theme" to "Theme",
            "settings.theme.dark" to "Dark",
            "settings.theme.light" to "Light",
            "settings.theme.system" to "System",
            "dashboard.recent" to "Recent",
            "dashboard.views" to "Views",
            "dashboard.engagement" to "Engagement",
            "dashboard.retention" to "Retention",
            "calendar.title" to "Publish calendar",
            "calendar.schedule" to "Schedule",
            "calendar.bestTime" to "Suggested best time",
            "effects.search" to "Search effects",
            "effects.none" to "No effects on this clip",
            "fonts.search" to "Search fonts",
            "cover.title" to "Cover",
            "cover.generate" to "Generate cover",
            "audio.mixer" to "Mixer",
            "audio.ducking" to "Auto ducking",
            "audio.beats" to "Beat grid",
            "captions.style" to "Caption style",
            "captions.karaoke" to "Word karaoke",
            "presence.editing" to "{name} is editing",
            "presence.online" to "{count} online",
            "tour.next" to "Next",
            "tour.skip" to "Skip tour",
            "tour.done" to "Done",
            "empty.projects.title" to "Create your first project",
            "empty.videos.title" to "This project has no videos",
            "confirm.deleteProject" to "Delete this project? It goes to trash.",
            "confirm.deleteVideo" to "Delete this video?",
        )

    fun get(
        locale: String,
        key: String,
        params: Map<String, Any> = emptyMap(),
    ): String {
        val table = if (locale.startsWith("es")) ES else EN
        var text = table[key] ?: EN[key] ?: ES[key] ?: return key
        for ((name, value) in params) text = text.replace("{$name}", value.toString())
        return text
    }

    fun missingKeys(): List<String> = (ES.keys - EN.keys).map { "en:$it" } + (EN.keys - ES.keys).map { "es:$it" }

    fun placeholderMismatches(): List<String> =
        ES.keys.intersect(EN.keys).filter { key ->
            placeholders(ES[key]!!) != placeholders(EN[key]!!)
        }

    private fun placeholders(text: String): Set<String> = Regex("\\{([a-zA-Z]+)\\}").findAll(text).map { it.groupValues[1] }.toSet()
}

object LocaleFormat {
    fun number(
        value: Double,
        locale: String,
        decimals: Int = 0,
    ): String {
        val raw = "%.${decimals}f".format(java.util.Locale.US, value)
        if (!locale.startsWith("es")) return groupThousands(raw, ',')
        return groupThousands(raw.replace('.', '#'), '.').replace('#', ',')
    }

    private fun groupThousands(
        raw: String,
        separator: Char,
    ): String {
        val negative = raw.startsWith("-")
        val body = raw.removePrefix("-")
        val intPart = body.substringBefore('.').substringBefore('#')
        val rest = body.substring(intPart.length)
        val grouped =
            intPart
                .reversed()
                .chunked(3)
                .joinToString(separator.toString())
                .reversed()
        return (if (negative) "-" else "") + grouped + rest
    }

    fun percent(
        fraction: Double,
        locale: String,
        decimals: Int = 0,
    ): String = number(fraction * 100, locale, decimals) + "%"

    fun relativeTime(
        atMs: Long,
        nowMs: Long,
        locale: String,
    ): String {
        val delta = nowMs - atMs
        val es = locale.startsWith("es")
        return when {
            delta < 45_000 -> if (es) "recién" else "just now"
            delta < 3600_000 ->
                Messages.get(
                    locale,
                    "time.minutesAgo",
                    mapOf("count" to maxOf(1, delta / 60_000)),
                )
            delta < 24 * 3600_000L ->
                Messages.get(
                    locale,
                    "time.hoursAgo",
                    mapOf("count" to delta / 3600_000),
                )
            delta < 7 * 24 * 3600_000L ->
                Messages.get(
                    locale,
                    "time.daysAgo",
                    mapOf("count" to delta / (24 * 3600_000L)),
                )
            else -> date(atMs, locale)
        }
    }

    /** Deterministic UTC date (yyyy-MM-dd) from epoch ms, no timezone database. */
    fun date(
        epochMs: Long,
        locale: String,
    ): String {
        val days = Math.floorDiv(epochMs, 86_400_000L)
        val (y, m, d) = civilFromDays(days)
        return if (locale.startsWith("es")) {
            "%02d/%02d/%04d".format(d, m, y)
        } else {
            "%04d-%02d-%02d".format(y, m, d)
        }
    }

    fun civilFromDays(daysSinceEpoch: Long): Triple<Int, Int, Int> {
        // Howard Hinnant's civil-from-days algorithm.
        val z = daysSinceEpoch + 719468
        val era = Math.floorDiv(z, 146097)
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        return Triple((y + if (m <= 2) 1 else 0).toInt(), m, d)
    }

    fun plural(
        locale: String,
        count: Long,
        one: String,
        other: String,
    ): String = if (count == 1L) one else other
}
