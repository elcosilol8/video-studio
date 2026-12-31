package com.rotalex.videostudio.core.engine.web

/** Keyboard shortcuts (#91): chord parsing/normalization, scopes, conflict
 *  detection, user remapping, sequence chords, cheat-sheet generation.
 *  Platform modifier: Ctrl on Windows/Linux, Cmd on macOS (stored as Ctrl,
 *  displayed per platform). */

enum class ShortcutScope { GLOBAL, TIMELINE, PREVIEW, INSPECTOR, DIALOG }

data class Chord(
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val key: String,
) {
    fun serialize(): String =
        buildString {
            if (ctrl) append("Ctrl+")
            if (alt) append("Alt+")
            if (shift) append("Shift+")
            append(key)
        }

    fun display(mac: Boolean): String {
        if (!mac) return serialize()
        return buildString {
            if (ctrl) append("\u2318")
            if (alt) append("\u2325")
            if (shift) append("\u21E7")
            append(key)
        }
    }

    companion object {
        private val KEY_ALIASES =
            mapOf(
                "esc" to "Escape",
                "del" to "Delete",
                "return" to "Enter",
                "spacebar" to "Space",
                " " to "Space",
                "arrowleft" to "Left",
                "arrowright" to "Right",
                "arrowup" to "Up",
                "arrowdown" to "Down",
                "plus" to "=",
                "minus" to "-",
                "comma" to ",",
                "period" to ".",
                "slash" to "/",
                "semicolon" to ";",
                "bracketleft" to "[",
                "bracketright" to "]",
            )

        fun parse(raw: String): Chord? {
            val parts = raw.split('+').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            var ctrl = false
            var shift = false
            var alt = false
            var key: String? = null
            for ((index, part) in parts.withIndex()) {
                when (part.lowercase()) {
                    "ctrl", "control", "cmd", "command", "meta", "\u2318" -> ctrl = true
                    "shift", "\u21e7" -> shift = true
                    "alt", "option", "\u2325" -> alt = true
                    else -> {
                        if (index != parts.lastIndex || key != null) return null
                        key = normalizeKey(part)
                    }
                }
            }
            return key?.let { Chord(ctrl, shift, alt, it) }
        }

        fun normalizeKey(raw: String): String {
            val lower = raw.lowercase()
            KEY_ALIASES[lower]?.let { return it }
            return when {
                raw.length == 1 -> raw.uppercase()
                lower.startsWith("f") && lower.drop(1).toIntOrNull() in 1..12 ->
                    raw.uppercase()
                else -> raw.replaceFirstChar { it.uppercase() }
            }
        }

        fun fromEvent(
            key: String,
            ctrlOrMeta: Boolean,
            shift: Boolean,
            alt: Boolean,
        ): Chord = Chord(ctrlOrMeta, shift, alt, normalizeKey(key))
    }
}

data class ShortcutDef(
    val id: String,
    val category: String,
    val scope: ShortcutScope,
    val defaultChord: String,
    val labelEs: String,
    val labelEn: String,
) {
    fun label(locale: String) = if (locale.startsWith("es")) labelEs else labelEn
}

class Keymap(
    val definitions: List<ShortcutDef> = ShortcutCatalog.ALL,
    val overrides: Map<String, String?> = emptyMap(),
) {
    fun chordFor(id: String): Chord? {
        if (overrides.containsKey(id)) return overrides[id]?.let { Chord.parse(it) }
        return definitions.firstOrNull { it.id == id }?.let { Chord.parse(it.defaultChord) }
    }

    fun isCustomized(id: String) = overrides.containsKey(id)

    /** Scope resolution: dialog > inspector/preview/timeline > global. */
    fun resolve(
        chord: Chord,
        activeScope: ShortcutScope,
    ): ShortcutDef? {
        val candidates = definitions.filter { chordFor(it.id) == chord }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { it.scope == activeScope }
            ?: candidates.firstOrNull { it.scope == ShortcutScope.GLOBAL }
    }

    data class Conflict(
        val chord: Chord,
        val scope: ShortcutScope,
        val ids: List<String>,
    )

    fun conflicts(): List<Conflict> {
        val byChordScope = mutableMapOf<Pair<Chord, ShortcutScope>, MutableList<String>>()
        for (def in definitions) {
            val chord = chordFor(def.id) ?: continue
            // A global binding conflicts with every scope; scoped ones only with their scope.
            val scopes =
                if (def.scope == ShortcutScope.GLOBAL) {
                    ShortcutScope.entries
                } else {
                    listOf(def.scope)
                }
            for (scope in scopes) {
                byChordScope.getOrPut(chord to scope) { mutableListOf() } += def.id
            }
        }
        // Intentional aliases (redo Ctrl+Shift+Z / Ctrl+Y) use distinct chords, so
        // any same-chord group here is a real conflict, except exact duplicates
        // of the same id registered under two scopes.
        return byChordScope.entries
            .map { (key, ids) -> Conflict(key.first, key.second, ids.distinct()) }
            .filter { it.ids.size > 1 }
            .sortedWith(compareBy({ it.chord.serialize() }, { it.scope.ordinal }))
    }

    fun withOverride(
        id: String,
        chord: String?,
    ): Keymap {
        require(definitions.any { it.id == id }) { "unknown shortcut $id" }
        if (chord != null) require(Chord.parse(chord) != null) { "invalid chord $chord" }
        return Keymap(definitions, overrides + (id to chord))
    }

    fun reset(id: String): Keymap = Keymap(definitions, overrides - id)

    fun resetAll(): Keymap = Keymap(definitions)

    fun exportJson(): JsonObject =
        jsonObj {
            "version" to 1
            "overrides" to
                jsonObj {
                    overrides.entries.sortedBy { it.key }.forEach { (k, v) ->
                        if (v == null) k to JsonNull else k to v
                    }
                }
        }

    fun search(
        query: String,
        locale: String = "es",
    ): List<ShortcutDef> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return definitions
        return definitions.filter { def ->
            def.id.lowercase().contains(q) ||
                def.label(locale).lowercase().contains(q) ||
                def.category.contains(q) ||
                (chordFor(def.id)?.serialize()?.lowercase()?.contains(q) == true)
        }
    }

    fun cheatSheet(
        locale: String = "es",
        mac: Boolean = false,
    ): Map<String, List<Pair<String, String>>> =
        definitions.groupBy { it.category }.mapValues { (_, defs) ->
            defs.mapNotNull { def -> chordFor(def.id)?.let { it.display(mac) to def.label(locale) } }
        }

    companion object {
        fun importJson(
            o: JsonObject,
            definitions: List<ShortcutDef> = ShortcutCatalog.ALL,
        ): Keymap {
            val overrides = mutableMapOf<String, String?>()
            val known = definitions.map { it.id }.toSet()
            o.obj("overrides")?.fields?.forEach { (k, v) ->
                if (k in known) overrides[k] = v.asString()
            }
            return Keymap(definitions, overrides)
        }

        /** Browser-reserved chords the webapp cannot reliably intercept. */
        val RESERVED =
            setOf(
                "Ctrl+W",
                "Ctrl+T",
                "Ctrl+N",
                "Ctrl+Q",
                "Ctrl+Tab",
                "Ctrl+Shift+T",
                "Ctrl+Shift+N",
                "Alt+F4",
                "Ctrl+Alt+Delete",
            )

        fun isReserved(chord: Chord): Boolean = chord.serialize() in RESERVED
    }
}

/** Two-stroke sequences (e.g. "g then t" go-to-timeline) with timeout. */
class ChordSequenceMatcher(
    val sequences: Map<List<Chord>, String>,
    val timeoutMs: Long = 800,
) {
    private var pending: List<Chord> = emptyList()
    private var lastMs: Long = 0

    fun feed(
        chord: Chord,
        nowMs: Long,
    ): String? {
        if (nowMs - lastMs > timeoutMs) pending = emptyList()
        lastMs = nowMs
        val candidate = pending + chord
        sequences[candidate]?.let {
            pending = emptyList()
            return it
        }
        pending =
            if (sequences.keys.any {
                    it.size > candidate.size &&
                        it.subList(0, candidate.size) == candidate
                }
            ) {
                candidate
            } else {
                emptyList()
            }
        return null
    }

    fun pendingCount() = pending.size

    fun reset() {
        pending = emptyList()
    }
}

object ShortcutCatalog {
    val ALL: List<ShortcutDef> =
        listOf(
            ShortcutDef("play.toggle", "playback", ShortcutScope.GLOBAL, "Space", "Reproducir/pausar", "Play/pause"),
            ShortcutDef("play.reverse", "playback", ShortcutScope.GLOBAL, "J", "Reproducir hacia atrás", "Play reverse"),
            ShortcutDef("play.stop", "playback", ShortcutScope.GLOBAL, "K", "Detener", "Stop"),
            ShortcutDef("play.forward", "playback", ShortcutScope.GLOBAL, "L", "Reproducir hacia adelante", "Play forward"),
            ShortcutDef("play.frame.back", "playback", ShortcutScope.GLOBAL, "Left", "Fotograma anterior", "Previous frame"),
            ShortcutDef("play.frame.forward", "playback", ShortcutScope.GLOBAL, "Right", "Fotograma siguiente", "Next frame"),
            ShortcutDef("play.second.back", "playback", ShortcutScope.GLOBAL, "Shift+Left", "Un segundo atrás", "One second back"),
            ShortcutDef(
                "play.second.forward",
                "playback",
                ShortcutScope.GLOBAL,
                "Shift+Right",
                "Un segundo adelante",
                "One second forward",
            ),
            ShortcutDef("play.start", "playback", ShortcutScope.GLOBAL, "Home", "Ir al inicio", "Go to start"),
            ShortcutDef("play.end", "playback", ShortcutScope.GLOBAL, "End", "Ir al final", "Go to end"),
            ShortcutDef("play.in", "playback", ShortcutScope.GLOBAL, "I", "Marcar entrada", "Mark in"),
            ShortcutDef("play.out", "playback", ShortcutScope.GLOBAL, "O", "Marcar salida", "Mark out"),
            ShortcutDef("play.clearInOut", "playback", ShortcutScope.GLOBAL, "Alt+I", "Limpiar entrada/salida", "Clear in/out"),
            ShortcutDef("play.loop", "playback", ShortcutScope.GLOBAL, "Ctrl+L", "Bucle", "Loop playback"),
            ShortcutDef("play.marker.next", "playback", ShortcutScope.GLOBAL, "Shift+M", "Marcador siguiente", "Next marker"),
            ShortcutDef("play.marker.prev", "playback", ShortcutScope.GLOBAL, "Ctrl+Shift+M", "Marcador anterior", "Previous marker"),
            ShortcutDef("play.edit.next", "playback", ShortcutScope.GLOBAL, "Down", "Corte siguiente", "Next edit"),
            ShortcutDef("play.edit.prev", "playback", ShortcutScope.GLOBAL, "Up", "Corte anterior", "Previous edit"),
            ShortcutDef("edit.undo", "editing", ShortcutScope.GLOBAL, "Ctrl+Z", "Deshacer", "Undo"),
            ShortcutDef("edit.redo", "editing", ShortcutScope.GLOBAL, "Ctrl+Shift+Z", "Rehacer", "Redo"),
            ShortcutDef("edit.redo.alt", "editing", ShortcutScope.GLOBAL, "Ctrl+Y", "Rehacer (alt)", "Redo (alt)"),
            ShortcutDef("edit.cut", "editing", ShortcutScope.TIMELINE, "Ctrl+X", "Cortar", "Cut"),
            ShortcutDef("edit.copy", "editing", ShortcutScope.TIMELINE, "Ctrl+C", "Copiar", "Copy"),
            ShortcutDef("edit.paste", "editing", ShortcutScope.TIMELINE, "Ctrl+V", "Pegar", "Paste"),
            ShortcutDef("edit.pasteAttributes", "editing", ShortcutScope.TIMELINE, "Ctrl+Alt+V", "Pegar atributos", "Paste attributes"),
            ShortcutDef("edit.delete", "editing", ShortcutScope.TIMELINE, "Delete", "Eliminar", "Delete"),
            ShortcutDef("edit.rippleDelete", "editing", ShortcutScope.TIMELINE, "Shift+Delete", "Eliminar con ripple", "Ripple delete"),
            ShortcutDef("edit.duplicate", "editing", ShortcutScope.TIMELINE, "Ctrl+D", "Duplicar", "Duplicate"),
            ShortcutDef("edit.split", "editing", ShortcutScope.TIMELINE, "Ctrl+K", "Dividir en el cabezal", "Split at playhead"),
            ShortcutDef("edit.splitAll", "editing", ShortcutScope.TIMELINE, "Ctrl+Shift+K", "Dividir todas las pistas", "Split all tracks"),
            ShortcutDef("edit.selectAll", "editing", ShortcutScope.TIMELINE, "Ctrl+A", "Seleccionar todo", "Select all"),
            ShortcutDef("edit.deselect", "editing", ShortcutScope.GLOBAL, "Ctrl+Shift+A", "Deseleccionar", "Deselect all"),
            ShortcutDef("edit.group", "editing", ShortcutScope.TIMELINE, "Ctrl+G", "Agrupar", "Group"),
            ShortcutDef("edit.ungroup", "editing", ShortcutScope.TIMELINE, "Ctrl+Shift+G", "Desagrupar", "Ungroup"),
            ShortcutDef("edit.lock", "editing", ShortcutScope.TIMELINE, "Ctrl+Shift+L", "Bloquear", "Lock"),
            ShortcutDef("edit.nudge.left", "editing", ShortcutScope.TIMELINE, "Alt+Left", "Mover 1 fotograma atrás", "Nudge 1 frame back"),
            ShortcutDef(
                "edit.nudge.right",
                "editing",
                ShortcutScope.TIMELINE,
                "Alt+Right",
                "Mover 1 fotograma adelante",
                "Nudge 1 frame forward",
            ),
            ShortcutDef(
                "edit.nudge.left10",
                "editing",
                ShortcutScope.TIMELINE,
                "Alt+Shift+Left",
                "Mover 10 fotogramas atrás",
                "Nudge 10 frames back",
            ),
            ShortcutDef(
                "edit.nudge.right10",
                "editing",
                ShortcutScope.TIMELINE,
                "Alt+Shift+Right",
                "Mover 10 fotogramas adelante",
                "Nudge 10 frames forward",
            ),
            ShortcutDef("edit.trim.start.left", "editing", ShortcutScope.TIMELINE, "[", "Recortar inicio -1", "Trim start -1"),
            ShortcutDef("edit.trim.start.right", "editing", ShortcutScope.TIMELINE, "]", "Recortar inicio +1", "Trim start +1"),
            ShortcutDef("edit.trim.end.left", "editing", ShortcutScope.TIMELINE, "Shift+[", "Recortar fin -1", "Trim end -1"),
            ShortcutDef("edit.trim.end.right", "editing", ShortcutScope.TIMELINE, "Shift+]", "Recortar fin +1", "Trim end +1"),
            ShortcutDef("edit.marker.add", "editing", ShortcutScope.GLOBAL, "M", "Añadir marcador", "Add marker"),
            ShortcutDef("edit.marker.delete", "editing", ShortcutScope.GLOBAL, "Alt+M", "Eliminar marcador", "Delete marker"),
            ShortcutDef("tool.select", "tools", ShortcutScope.GLOBAL, "V", "Herramienta selección", "Selection tool"),
            ShortcutDef("tool.blade", "tools", ShortcutScope.GLOBAL, "B", "Herramienta cuchilla", "Blade tool"),
            ShortcutDef("tool.hand", "tools", ShortcutScope.GLOBAL, "H", "Herramienta mano", "Hand tool"),
            ShortcutDef("tool.text", "tools", ShortcutScope.GLOBAL, "T", "Herramienta texto", "Text tool"),
            ShortcutDef("tool.zoom", "tools", ShortcutScope.GLOBAL, "Z", "Herramienta zoom", "Zoom tool"),
            ShortcutDef("tool.slip", "tools", ShortcutScope.GLOBAL, "Y", "Herramienta slip", "Slip tool"),
            ShortcutDef("tool.ripple", "tools", ShortcutScope.GLOBAL, "R", "Herramienta ripple", "Ripple tool"),
            ShortcutDef("view.zoomIn", "view", ShortcutScope.TIMELINE, "Ctrl+=", "Acercar línea de tiempo", "Zoom timeline in"),
            ShortcutDef("view.zoomOut", "view", ShortcutScope.TIMELINE, "Ctrl+-", "Alejar línea de tiempo", "Zoom timeline out"),
            ShortcutDef("view.zoomFit", "view", ShortcutScope.TIMELINE, "Shift+Z", "Ajustar a ventana", "Zoom to fit"),
            ShortcutDef("view.snap", "view", ShortcutScope.TIMELINE, "S", "Ajuste magnético", "Toggle snapping"),
            ShortcutDef("view.safeAreas", "view", ShortcutScope.PREVIEW, "Shift+S", "Áreas seguras", "Safe areas"),
            ShortcutDef("view.guides", "view", ShortcutScope.PREVIEW, "Ctrl+;", "Guías", "Guides"),
            ShortcutDef("view.fullscreen", "view", ShortcutScope.GLOBAL, "F", "Pantalla completa", "Fullscreen preview"),
            ShortcutDef("view.focusMode", "view", ShortcutScope.GLOBAL, "Ctrl+.", "Modo enfoque", "Focus mode"),
            ShortcutDef("panel.assets", "panels", ShortcutScope.GLOBAL, "Ctrl+1", "Panel recursos", "Assets panel"),
            ShortcutDef("panel.effects", "panels", ShortcutScope.GLOBAL, "Ctrl+2", "Panel efectos", "Effects panel"),
            ShortcutDef("panel.text", "panels", ShortcutScope.GLOBAL, "Ctrl+3", "Panel texto", "Text panel"),
            ShortcutDef("panel.audio", "panels", ShortcutScope.GLOBAL, "Ctrl+4", "Panel audio", "Audio panel"),
            ShortcutDef("panel.inspector", "panels", ShortcutScope.GLOBAL, "Ctrl+5", "Inspector", "Inspector"),
            ShortcutDef("panel.captions", "panels", ShortcutScope.GLOBAL, "Ctrl+6", "Panel subtítulos", "Captions panel"),
            ShortcutDef("panel.render", "panels", ShortcutScope.GLOBAL, "Ctrl+7", "Panel render", "Render panel"),
            ShortcutDef("panel.history", "panels", ShortcutScope.GLOBAL, "Ctrl+8", "Historial", "History panel"),
            ShortcutDef("file.save", "file", ShortcutScope.GLOBAL, "Ctrl+S", "Guardar", "Save"),
            ShortcutDef("file.saveAs", "file", ShortcutScope.GLOBAL, "Ctrl+Shift+S", "Guardar como", "Save as"),
            ShortcutDef("file.export", "file", ShortcutScope.GLOBAL, "Ctrl+E", "Exportar", "Export"),
            ShortcutDef("file.render", "file", ShortcutScope.GLOBAL, "Ctrl+Shift+E", "Renderizar", "Render"),
            ShortcutDef("file.import", "file", ShortcutScope.GLOBAL, "Ctrl+I", "Importar recursos", "Import assets"),
            ShortcutDef("file.newProject", "file", ShortcutScope.GLOBAL, "Ctrl+Alt+N", "Proyecto nuevo", "New project"),
            ShortcutDef("file.openProject", "file", ShortcutScope.GLOBAL, "Ctrl+O", "Abrir proyecto", "Open project"),
            ShortcutDef("file.duplicateVideo", "file", ShortcutScope.GLOBAL, "Ctrl+Shift+D", "Duplicar video", "Duplicate video"),
            ShortcutDef("app.search", "app", ShortcutScope.GLOBAL, "Ctrl+P", "Buscar comando", "Command palette"),
            ShortcutDef("app.shortcuts", "app", ShortcutScope.GLOBAL, "Ctrl+/", "Atajos de teclado", "Keyboard shortcuts"),
            ShortcutDef("app.settings", "app", ShortcutScope.GLOBAL, "Ctrl+,", "Ajustes", "Settings"),
            ShortcutDef("app.help", "app", ShortcutScope.GLOBAL, "F1", "Ayuda", "Help"),
            ShortcutDef("app.escape", "app", ShortcutScope.GLOBAL, "Escape", "Cancelar/cerrar", "Cancel/close"),
            ShortcutDef("app.confirm", "app", ShortcutScope.DIALOG, "Enter", "Confirmar", "Confirm"),
            ShortcutDef(
                "timeline.track.addVideo",
                "timeline",
                ShortcutScope.TIMELINE,
                "Ctrl+Alt+Shift+V",
                "Añadir pista de video",
                "Add video track",
            ),
            ShortcutDef(
                "timeline.track.addAudio",
                "timeline",
                ShortcutScope.TIMELINE,
                "Ctrl+Alt+Shift+A",
                "Añadir pista de audio",
                "Add audio track",
            ),
            ShortcutDef(
                "timeline.track.addText",
                "timeline",
                ShortcutScope.TIMELINE,
                "Ctrl+Alt+Shift+T",
                "Añadir pista de texto",
                "Add text track",
            ),
            ShortcutDef("timeline.track.lock", "timeline", ShortcutScope.TIMELINE, "Ctrl+Alt+L", "Bloquear pista", "Lock track"),
            ShortcutDef("timeline.track.mute", "timeline", ShortcutScope.TIMELINE, "Ctrl+Alt+M", "Silenciar pista", "Mute track"),
            ShortcutDef("timeline.track.solo", "timeline", ShortcutScope.TIMELINE, "Ctrl+Alt+S", "Solo pista", "Solo track"),
            ShortcutDef("audio.volume.up", "audio", ShortcutScope.TIMELINE, "Ctrl+Up", "Subir volumen", "Volume up"),
            ShortcutDef("audio.volume.down", "audio", ShortcutScope.TIMELINE, "Ctrl+Down", "Bajar volumen", "Volume down"),
            ShortcutDef("audio.muteClip", "audio", ShortcutScope.TIMELINE, "Shift+U", "Silenciar clip", "Mute clip"),
            ShortcutDef("audio.fadeIn", "audio", ShortcutScope.TIMELINE, "Alt+F", "Fundido de entrada", "Audio fade in"),
            ShortcutDef("audio.fadeOut", "audio", ShortcutScope.TIMELINE, "Alt+Shift+F", "Fundido de salida", "Audio fade out"),
            ShortcutDef("text.bold", "text", ShortcutScope.INSPECTOR, "Ctrl+B", "Negrita", "Bold"),
            ShortcutDef("text.italic", "text", ShortcutScope.INSPECTOR, "Ctrl+Shift+I", "Cursiva", "Italic"),
            ShortcutDef("text.alignLeft", "text", ShortcutScope.INSPECTOR, "Ctrl+Shift+Left", "Alinear izquierda", "Align left"),
            ShortcutDef("text.alignCenter", "text", ShortcutScope.INSPECTOR, "Ctrl+Shift+C", "Centrar", "Align center"),
            ShortcutDef("text.alignRight", "text", ShortcutScope.INSPECTOR, "Ctrl+Shift+Right", "Alinear derecha", "Align right"),
            ShortcutDef("keyframe.add", "animation", ShortcutScope.INSPECTOR, "Alt+K", "Añadir keyframe", "Add keyframe"),
            ShortcutDef("keyframe.next", "animation", ShortcutScope.INSPECTOR, "Alt+Right", "Keyframe siguiente", "Next keyframe"),
            ShortcutDef("keyframe.prev", "animation", ShortcutScope.INSPECTOR, "Alt+Left", "Keyframe anterior", "Previous keyframe"),
            ShortcutDef("keyframe.delete", "animation", ShortcutScope.INSPECTOR, "Alt+Delete", "Eliminar keyframe", "Delete keyframe"),
        )

    fun byId(id: String): ShortcutDef? = ALL.firstOrNull { it.id == id }

    fun categories(): List<String> = ALL.map { it.category }.distinct()
}
