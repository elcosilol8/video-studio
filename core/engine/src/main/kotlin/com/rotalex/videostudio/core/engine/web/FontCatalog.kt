package com.rotalex.videostudio.core.engine.web

/** Font + text-style catalogs for the web editor (#91). Fonts are referenced by
 *  id; the shell loads them (self-hosted woff2) and the engine resolves the same
 *  ids at render time, so preview and render agree. */
data class FontDef(
    val id: String,
    val family: String,
    val category: String,
    val weights: List<Int>,
) {
    fun nearestWeight(requested: Int): Int =
        weights.minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it - requested) }
                .thenBy { if (requested >= 600) -it else it },
        ) ?: 400

    fun cssFamily(): String =
        "'$family', " +
            when (category) {
                "serif" -> "serif"
                "mono" -> "monospace"
                "handwriting" -> "cursive"
                else -> "sans-serif"
            }
}

data class TextStyleDef(
    val id: String,
    val labelEs: String,
    val labelEn: String,
    val fontId: String,
    val fontSizePx: Int,
    val fontWeight: Int,
    val color: String,
    val background: String?,
    val align: String,
) {
    fun label(locale: String) = if (locale.startsWith("es")) labelEs else labelEn

    fun contrastOk(): Boolean {
        val fg = Rgba.parse(color) ?: return false
        val bg = background?.let { Rgba.parse(it) } ?: Rgba(10, 17, 40)
        return fg.meetsWcag(bg, largeText = fontSizePx >= 32)
    }
}

object FontCatalog {
    val FONTS: List<FontDef> =
        listOf(
            FontDef("inter", "Inter", "sans", listOf(400, 500, 600, 700, 800)),
            FontDef("roboto", "Roboto", "sans", listOf(400, 500, 700)),
            FontDef("montserrat", "Montserrat", "sans", listOf(400, 600, 700, 800, 900)),
            FontDef("poppins", "Poppins", "sans", listOf(400, 500, 600, 700)),
            FontDef("oswald", "Oswald", "condensed", listOf(400, 500, 600, 700)),
            FontDef("bebas-neue", "Bebas Neue", "condensed", listOf(400)),
            FontDef("anton", "Anton", "condensed", listOf(400)),
            FontDef("archivo", "Archivo", "sans", listOf(400, 600, 800)),
            FontDef("work-sans", "Work Sans", "sans", listOf(400, 600, 700)),
            FontDef("dm-sans", "DM Sans", "sans", listOf(400, 500, 700)),
            FontDef("space-grotesk", "Space Grotesk", "sans", listOf(400, 500, 700)),
            FontDef("sora", "Sora", "sans", listOf(400, 600, 700)),
            FontDef("manrope", "Manrope", "sans", listOf(400, 600, 800)),
            FontDef("playfair-display", "Playfair Display", "serif", listOf(400, 600, 700, 900)),
            FontDef("lora", "Lora", "serif", listOf(400, 600, 700)),
            FontDef("merriweather", "Merriweather", "serif", listOf(400, 700, 900)),
            FontDef("source-serif", "Source Serif 4", "serif", listOf(400, 600, 700)),
            FontDef("jetbrains-mono", "JetBrains Mono", "mono", listOf(400, 600, 700)),
            FontDef("ibm-plex-mono", "IBM Plex Mono", "mono", listOf(400, 600)),
            FontDef("space-mono", "Space Mono", "mono", listOf(400, 700)),
            FontDef("caveat", "Caveat", "handwriting", listOf(400, 600, 700)),
            FontDef("permanent-marker", "Permanent Marker", "handwriting", listOf(400)),
            FontDef("archivo-black", "Archivo Black", "sans", listOf(400)),
            FontDef("league-spartan", "League Spartan", "sans", listOf(400, 700, 900)),
            FontDef("barlow-condensed", "Barlow Condensed", "condensed", listOf(400, 600, 700)),
            FontDef("fjalla-one", "Fjalla One", "condensed", listOf(400)),
            FontDef("rubik", "Rubik", "sans", listOf(400, 500, 700)),
            FontDef("nunito", "Nunito", "sans", listOf(400, 700, 900)),
            FontDef("quicksand", "Quicksand", "sans", listOf(400, 600, 700)),
            FontDef("raleway", "Raleway", "sans", listOf(400, 600, 800)),
        )
    val TEXT_STYLES: List<TextStyleDef> =
        listOf(
            TextStyleDef("title-hero", "Título hero", "Hero title", "anton", 96, 900, "#FFFFFF", null, "center"),
            TextStyleDef("title-neon", "Título neón", "Neon title", "bebas-neue", 88, 400, "#4CC9F0", null, "center"),
            TextStyleDef("subtitle-clean", "Subtítulo limpio", "Clean subtitle", "inter", 44, 600, "#FFFFFF", "#000000", "center"),
            TextStyleDef("karaoke-bold", "Karaoke fuerte", "Bold karaoke", "montserrat", 54, 800, "#FFFFFF", "#0A1128", "center"),
            TextStyleDef("lower-third", "Zócalo", "Lower third", "inter", 36, 600, "#FFFFFF", "#0A1128", "left"),
            TextStyleDef("quote-serif", "Cita serif", "Serif quote", "playfair-display", 52, 600, "#FFFFFF", null, "center"),
            TextStyleDef("mono-terminal", "Terminal mono", "Mono terminal", "jetbrains-mono", 36, 600, "#3DDC84", "#000000", "left"),
            TextStyleDef("marker-note", "Nota marcador", "Marker note", "caveat", 56, 700, "#FFC300", null, "center"),
            TextStyleDef("poster-condensed", "Póster condensado", "Poster condensed", "oswald", 110, 700, "#FFC300", null, "left"),
            TextStyleDef("minimal-caption", "Pie minimalista", "Minimal caption", "dm-sans", 32, 500, "#FFFFFF", null, "left"),
            TextStyleDef("big-number", "Número grande", "Big number", "archivo-black", 160, 400, "#FFFFFF", null, "center"),
            TextStyleDef("outline-display", "Contorno display", "Outline display", "league-spartan", 92, 900, "#FFFFFF", null, "center"),
            TextStyleDef("soft-rounded", "Redondeado suave", "Soft rounded", "nunito", 48, 800, "#FFFFFF", "#1282A2", "center"),
            TextStyleDef("editorial", "Editorial", "Editorial", "lora", 46, 600, "#FFFFFF", null, "left"),
            TextStyleDef("sport-condensed", "Deportivo", "Sport condensed", "barlow-condensed", 84, 700, "#FFFFFF", null, "center"),
            TextStyleDef(
                "handwritten-label",
                "Etiqueta manuscrita",
                "Handwritten label",
                "permanent-marker",
                44,
                400,
                "#FFC300",
                null,
                "center",
            ),
        )

    fun font(id: String): FontDef? = FONTS.firstOrNull { it.id == id }

    fun textStyle(id: String): TextStyleDef? = TEXT_STYLES.firstOrNull { it.id == id }

    fun byCategory(category: String): List<FontDef> = FONTS.filter { it.category == category }

    fun search(query: String): List<FontDef> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return FONTS
        return FONTS.filter { it.family.lowercase().contains(q) || it.category.contains(q) }
    }
}

data class TourStep(
    val id: String,
    val target: String,
    val titleEs: String,
    val titleEn: String,
    val bodyEs: String,
    val bodyEn: String,
    val placement: String = "bottom",
)

object Onboarding {
    val EDITOR_TOUR: List<TourStep> =
        listOf(
            TourStep(
                "welcome",
                "preview",
                "Tu estudio de video",
                "Your video studio",
                "Creá videos verticales con presets deterministas: mismo proyecto, mismo resultado.",
                "Create vertical videos with deterministic presets: same project, same result.",
            ),
            TourStep(
                "timeline",
                "timeline",
                "Línea de tiempo",
                "Timeline",
                "Arrastrá clips, dividí con Ctrl+K y ajustá con imán a otros bordes.",
                "Drag clips, split with Ctrl+K and snap to other edges.",
            ),
            TourStep(
                "assets",
                "panel-assets",
                "Recursos",
                "Assets",
                "Subí imágenes, video y audio; quedan en tu cuenta para todos tus proyectos.",
                "Upload images, video and audio; they stay in your account for every project.",
            ),
            TourStep(
                "inspector",
                "panel-inspector",
                "Inspector",
                "Inspector",
                "Opacidad, escala, velocidad y keyframes del clip seleccionado.",
                "Opacity, scale, speed and keyframes for the selected clip.",
            ),
            TourStep(
                "captions",
                "panel-captions",
                "Subtítulos karaoke",
                "Karaoke captions",
                "Generá subtítulos y quemalos en el render, palabra por palabra.",
                "Generate captions and burn them into the render, word by word.",
            ),
            TourStep(
                "render",
                "panel-render",
                "Renderizar",
                "Render",
                "Elegí un preset de plataforma y seguí el progreso en vivo.",
                "Pick a platform preset and watch progress live.",
            ),
            TourStep(
                "shortcuts",
                "app",
                "Atajos",
                "Shortcuts",
                "Ctrl+P abre la paleta de comandos; Ctrl+/ muestra todos los atajos.",
                "Ctrl+P opens the command palette; Ctrl+/ shows every shortcut.",
            ),
        )

    fun nextStep(completed: Set<String>): TourStep? = EDITOR_TOUR.firstOrNull { it.id !in completed }

    fun progress(completed: Set<String>): Double = EDITOR_TOUR.count { it.id in completed }.toDouble() / EDITOR_TOUR.size
}
