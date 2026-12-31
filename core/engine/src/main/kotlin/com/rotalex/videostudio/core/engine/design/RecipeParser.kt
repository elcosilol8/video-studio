package com.rotalex.videostudio.core.engine.design

/**
 * Parser and writer for the declared-design text format the CLI reads.
 * Line based, diff friendly, no dependency:
 *
 * ```
 * video: hazlo-d01
 * account: hazlo-ahora
 * canvas: 1080x1920
 * palette: background #0A1128, ink #FFFFFF, accent #FFC300
 * typography: display=Archivo, body=Archivo, mono=JetBrains Mono, display-size=96, support-size=40, caption-size=52
 * waiver: D-02 scene=s2 reason=second accent is the data series color
 * scene: s1 duration=4500
 *   idea: one idea, stated plainly
 *   beat: the counter ticks from 0 to 3
 *   hook: Hacé esto hoy
 *   text: display "Hacé esto hoy" size=96 color=#FFFFFF bold
 *   text: support "Tres minutos alcanzan" size=40 color=#DCE6F5
 *   caption: size=52 band=80,1320,920,180 karaoke
 *   motion: easing=exponential-out target=title moments=1
 *   background: solid
 *   containers: card > group
 * end
 * ```
 *
 * Unknown keys are diagnostics, not silent skips: a typo in a recipe must
 * not quietly disable a declaration.
 */

/** One parse problem with its 1-based line number. */
public data class RecipeDiagnostic(
    public val line: Int,
    public val message: String,
    public val isError: Boolean = true,
) {
    override fun toString(): String = "line $line: $message"
}

/** Parse outcome: the design when usable, plus every diagnostic found. */
public data class RecipeParseResult(
    public val design: VideoDesign?,
    public val diagnostics: List<RecipeDiagnostic>,
) {
    public val errors: List<RecipeDiagnostic> get() = diagnostics.filter { it.isError }
    public val isUsable: Boolean get() = design != null && errors.isEmpty()
}

private class SceneBuilder(
    val id: String,
    val durationMs: Int,
) {
    var idea: String? = null
    var proofBeat: String? = null
    var hookText: String? = null
    var palette: Palette? = null
    var typography: Typography? = null
    val texts = mutableListOf<TextElement>()
    var containers: ContainerNode = ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT)
    var motion: MotionSpec = MotionSpec()
    var background: BackgroundSpec = BackgroundSpec()
    var captions: CaptionSpec? = null

    fun build(): Scene =
        Scene(
            id = id,
            durationMs = durationMs,
            idea = idea,
            proofBeat = proofBeat,
            hookText = hookText,
            palette = palette,
            typography = typography,
            texts = texts.toList(),
            containers = containers,
            motion = motion,
            background = background,
            captions = captions,
        )
}

/**
 * Parses recipe text into a [VideoDesign]. Defaults for palette and
 * typography are declared in diagnostics when the recipe omits them, so a
 * minimal recipe still checks, but visibly.
 */
public fun parseRecipe(text: String): RecipeParseResult {
    val diagnostics = mutableListOf<RecipeDiagnostic>()
    var videoId: String? = null
    var accountId: String? = null
    var canvas = CanvasSpec.VERTICAL_9_16
    var palette: Palette? = null
    var typography: Typography? = null
    val waivers = mutableListOf<Waiver>()
    val scenes = mutableListOf<Scene>()
    var current: SceneBuilder? = null

    fun error(
        line: Int,
        message: String,
    ) {
        diagnostics += RecipeDiagnostic(line, message, isError = true)
    }

    fun note(
        line: Int,
        message: String,
    ) {
        diagnostics += RecipeDiagnostic(line, message, isError = false)
    }

    fun closeScene(line: Int) {
        val builder =
            current ?: run {
                error(line, "'end' without an open scene")
                return
            }
        scenes += builder.build()
        current = null
    }

    text.lines().forEachIndexed { index, rawLine ->
        val line = index + 1
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
        if (trimmed == "end") {
            closeScene(line)
            return@forEachIndexed
        }
        val colon = trimmed.indexOf(':')
        if (colon <= 0) {
            error(line, "expected 'key: value', got '$trimmed'")
            return@forEachIndexed
        }
        val key = trimmed.substring(0, colon).trim().lowercase()
        val value = trimmed.substring(colon + 1).trim()
        val scene = current
        if (scene == null) {
            when (key) {
                "video" -> videoId = value
                "account" -> accountId = value
                "canvas" ->
                    parseCanvas(value)?.let { canvas = it }
                        ?: error(line, "bad canvas '$value', expected WxH or 9:16, 1:1, 16:9")
                "palette" -> palette = parsePalette(value, line, diagnostics)
                "typography" -> typography = parseTypography(value, line, diagnostics)
                "waiver" -> parseWaiver(value, line, diagnostics)?.let { waivers += it }
                "scene" -> {
                    val parts = value.split(Regex("\\s+"))
                    val id = parts.firstOrNull().orEmpty()
                    val duration =
                        parts
                            .drop(1)
                            .firstOrNull { it.startsWith("duration=") }
                            ?.substringAfter('=')
                            ?.toIntOrNull()
                    if (id.isBlank()) {
                        error(line, "scene needs an id")
                    } else if (duration == null || duration <= 0) {
                        error(line, "scene '$id' needs duration=<ms>")
                        current = SceneBuilder(id, durationMs = 1000)
                    } else {
                        current = SceneBuilder(id, durationMs = duration)
                    }
                }
                else -> error(line, "unknown key '$key' outside a scene")
            }
        } else {
            when (key) {
                "idea" -> scene.idea = value
                "beat", "proof-beat" -> scene.proofBeat = value
                "hook" -> scene.hookText = value
                "palette" -> scene.palette = parsePalette(value, line, diagnostics)
                "typography" -> scene.typography = parseTypography(value, line, diagnostics)
                "text" -> parseTextElement(value, scene, line, diagnostics)?.let { scene.texts += it }
                "caption", "captions" -> scene.captions = parseCaption(value, line, diagnostics)
                "motion" -> scene.motion = parseMotion(value, scene.motion, line, diagnostics)
                "background" -> scene.background = parseBackground(value, line, diagnostics)
                "containers" -> scene.containers = parseContainers(value, line, diagnostics)
                "waiver" ->
                    parseWaiver(value, line, diagnostics, defaultSceneId = scene.id)
                        ?.let { waivers += it }
                else -> error(line, "unknown key '$key' in scene '${scene.id}'")
            }
        }
    }
    val unclosed = current
    if (unclosed != null) {
        error(text.lines().size, "scene '${unclosed.id}' is missing its closing 'end'")
        scenes += unclosed.build()
        current = null
    }
    if (videoId.isNullOrBlank()) error(1, "recipe declares no 'video:' id")
    if (accountId.isNullOrBlank()) error(1, "recipe declares no 'account:' id")
    if (palette == null) {
        note(1, "no palette declared; using neutral default palette")
        palette = Palette.of(RgbColor.parse("#101418"), RgbColor.WHITE, RgbColor.parse("#FFC300"))
    }
    if (typography == null) {
        note(1, "no typography declared; using default-looking faces, D-06 will judge them")
        typography =
            Typography(
                displayFont = "Inter",
                bodyFont = "Inter",
                monoFont = "JetBrains Mono",
                displaySizePx = 96,
                supportSizePx = 40,
                captionSizePx = 52,
            )
    }
    val design =
        if (videoId.isNullOrBlank() || accountId.isNullOrBlank()) {
            null
        } else {
            VideoDesign(
                id = videoId,
                accountId = accountId,
                canvas = canvas,
                palette = palette,
                typography = typography,
                scenes = scenes,
                waivers = waivers,
            )
        }
    return RecipeParseResult(design = design, diagnostics = diagnostics)
}

private fun parseCanvas(value: String): CanvasSpec? =
    when (value.trim()) {
        "9:16" -> CanvasSpec.VERTICAL_9_16
        "1:1" -> CanvasSpec.SQUARE_1_1
        "16:9" -> CanvasSpec.HORIZONTAL_16_9
        else -> {
            val match = Regex("""(\d+)x(\d+)""").matchEntire(value.trim())
            if (match == null) {
                null
            } else {
                val width = match.groupValues[1].toInt()
                val height = match.groupValues[2].toInt()
                val vertical = height > width
                CanvasSpec(
                    width = width,
                    height = height,
                    safeTopPx = if (vertical) 220 else 72,
                    safeBottomPx = if (vertical) 420 else 96,
                )
            }
        }
    }

private fun parsePalette(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): Palette? {
    val colors = mutableListOf<PaletteColor>()
    for (entry in value.split(',')) {
        val parts = entry.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size < 2) {
            diagnostics += RecipeDiagnostic(line, "bad palette entry '${entry.trim()}'")
            continue
        }
        val name = parts[0].lowercase()
        val color = RgbColor.parseOrNull(parts[1])
        if (color == null) {
            diagnostics += RecipeDiagnostic(line, "bad color '${parts[1]}' for '$name'")
            continue
        }
        val role =
            when {
                parts.size >= 3 -> runCatching { ColorRole.valueOf(parts[2].uppercase()) }.getOrNull()
                name == "background" || name == "bg" -> ColorRole.BACKGROUND
                name == "ink" || name == "text" -> ColorRole.INK
                name == "accent" -> ColorRole.ACCENT
                name.startsWith("neutral") -> ColorRole.NEUTRAL
                else -> ColorRole.EXTRA
            }
        if (role == null) {
            diagnostics += RecipeDiagnostic(line, "unknown color role '${parts[2]}'")
            continue
        }
        colors += PaletteColor(name = name, color = color, role = role)
    }
    return if (colors.isEmpty()) null else Palette(colors)
}

private fun keyValuePairs(value: String): Map<String, String> {
    val pairs = linkedMapOf<String, String>()
    for (entry in value.split(',')) {
        val equals = entry.indexOf('=')
        if (equals <= 0) continue
        pairs[entry.substring(0, equals).trim().lowercase()] =
            entry.substring(equals + 1).trim().trim('"', '\'')
    }
    return pairs
}

private fun parseTypography(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): Typography? {
    val pairs = keyValuePairs(value)

    fun intValue(
        key: String,
        default: Int,
    ): Int {
        val raw = pairs[key] ?: return default
        return raw.toIntOrNull() ?: run {
            diagnostics += RecipeDiagnostic(line, "typography $key is not a number: '$raw'")
            default
        }
    }
    return Typography(
        displayFont = pairs["display"] ?: pairs["display-font"] ?: "Inter",
        bodyFont = pairs["body"] ?: pairs["body-font"] ?: "Inter",
        monoFont = pairs["mono"] ?: pairs["mono-font"] ?: "JetBrains Mono",
        displaySizePx = intValue("display-size", 96),
        supportSizePx = intValue("support-size", 40),
        captionSizePx = intValue("caption-size", 52),
        displayWeight = intValue("display-weight", 700),
        bodyWeight = intValue("body-weight", 400),
    )
}

private fun parseWaiver(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
    defaultSceneId: String? = null,
): Waiver? {
    val reasonMarker = "reason="
    val reasonIndex = value.indexOf(reasonMarker)
    val head = if (reasonIndex >= 0) value.substring(0, reasonIndex).trim() else value.trim()
    val reason = if (reasonIndex >= 0) value.substring(reasonIndex + reasonMarker.length).trim() else ""
    val tokens = head.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val ruleCode = tokens.firstOrNull()
    if (ruleCode == null) {
        diagnostics += RecipeDiagnostic(line, "waiver needs a rule code")
        return null
    }
    var sceneId = defaultSceneId
    var elementId: String? = null
    for (token in tokens.drop(1)) {
        when {
            token.startsWith("scene=") -> sceneId = token.substringAfter('=')
            token.startsWith("element=") -> elementId = token.substringAfter('=')
            else -> diagnostics += RecipeDiagnostic(line, "unknown waiver token '$token'")
        }
    }
    val scope =
        when {
            sceneId != null && elementId != null -> WaiverScope.ElementScope(sceneId, elementId)
            sceneId != null -> WaiverScope.SceneScope(sceneId)
            else -> WaiverScope.Video
        }
    return Waiver(ruleId = ruleCode.uppercase(), scope = scope, reason = reason)
}

private fun parseTextElement(
    value: String,
    scene: SceneBuilder,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): TextElement? {
    val quoteStart = value.indexOf('"')
    val quoteEnd = if (quoteStart >= 0) value.indexOf('"', quoteStart + 1) else -1
    if (quoteStart < 0 || quoteEnd < 0) {
        diagnostics += RecipeDiagnostic(line, "text needs a quoted string: text: display \"...\" size=96")
        return null
    }
    val head = value.substring(0, quoteStart).trim()
    val text = value.substring(quoteStart + 1, quoteEnd)
    val tail = value.substring(quoteEnd + 1).trim()
    val roleName = head.split(Regex("\\s+")).firstOrNull().orEmpty()
    val role =
        when (roleName.lowercase()) {
            "display" -> TextRole.DISPLAY
            "support" -> TextRole.SUPPORT
            "caption" -> TextRole.CAPTION
            "kicker", "eyebrow" -> TextRole.KICKER
            "code" -> TextRole.CODE
            "data" -> TextRole.DATA
            "label" -> TextRole.LABEL
            "number", "decorative-number" -> TextRole.DECORATIVE_NUMBER
            else -> {
                diagnostics += RecipeDiagnostic(line, "unknown text role '$roleName'")
                return null
            }
        }
    val options = tail.split(Regex("\\s+")).filter { it.isNotEmpty() }
    var id: String? = null
    var sizePx: Int? = null
    var color: RgbColor? = null
    var font: String? = null
    var bold = false
    var uppercase = false
    var gradient: GradientSpec? = null
    var bounds: Rect? = null
    var tracking = 0.0
    for (option in options) {
        when {
            option == "bold" -> bold = true
            option == "uppercase" -> uppercase = true
            option.startsWith("id=") -> id = option.substringAfter('=')
            option.startsWith("size=") -> sizePx = option.substringAfter('=').toIntOrNull()
            option.startsWith("color=") -> color = RgbColor.parseOrNull(option.substringAfter('='))
            option.startsWith("font=") -> font = option.substringAfter('=').replace('_', ' ')
            option.startsWith("tracking=") -> tracking = option.substringAfter('=').toDoubleOrNull() ?: 0.0
            option.startsWith("gradient=") -> {
                val stops =
                    option
                        .substringAfter('=')
                        .split("..")
                        .mapNotNull { RgbColor.parseOrNull(it) }
                if (stops.size >= 2) {
                    gradient = GradientSpec(stops)
                } else {
                    diagnostics += RecipeDiagnostic(line, "gradient needs two stops: gradient=#111111..#222222")
                }
            }
            option.startsWith("bounds=") -> bounds = parseRect(option.substringAfter('='))
            else -> diagnostics += RecipeDiagnostic(line, "unknown text option '$option'")
        }
    }
    val defaultSize =
        when (role) {
            TextRole.DISPLAY -> 96
            TextRole.CAPTION -> 52
            TextRole.KICKER, TextRole.LABEL -> 28
            else -> 40
        }
    val resolvedId = id ?: "${role.name.lowercase()}-${scene.texts.count { it.role == role } + 1}"
    return TextElement(
        id = resolvedId,
        role = role,
        text = text,
        fontFamily = font ?: defaultFontForRole(role),
        sizePx = sizePx ?: defaultSize,
        color = color ?: RgbColor.WHITE,
        gradient = gradient,
        bold = bold,
        bounds = bounds,
        uppercase = uppercase,
        letterSpacingEm = tracking,
    )
}

private fun defaultFontForRole(role: TextRole): String =
    when (role) {
        TextRole.CODE, TextRole.DATA -> "JetBrains Mono"
        else -> "Archivo"
    }

private fun parseRect(value: String): Rect? {
    val parts = value.split(',').map { it.trim().toIntOrNull() }
    if (parts.size != 4 || parts.any { it == null }) return null
    return Rect(parts[0]!!, parts[1]!!, parts[2]!!, parts[3]!!)
}

private fun parseCaption(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): CaptionSpec? {
    var sizePx = 52
    var band = Rect(80, 1320, 920, 180)
    var karaoke = true
    var maxLines = 2
    var color = RgbColor.WHITE
    var backdrop: RgbColor? = null
    for (option in value.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
        when {
            option == "karaoke" -> karaoke = true
            option == "no-karaoke" -> karaoke = false
            option.startsWith("size=") -> sizePx = option.substringAfter('=').toIntOrNull() ?: sizePx
            option.startsWith("band=") ->
                band = parseRect(option.substringAfter('=')) ?: run {
                    diagnostics += RecipeDiagnostic(line, "bad caption band '$option', expected band=x,y,w,h")
                    band
                }
            option.startsWith("lines=") -> maxLines = option.substringAfter('=').toIntOrNull() ?: maxLines
            option.startsWith("color=") -> color = RgbColor.parseOrNull(option.substringAfter('=')) ?: color
            option.startsWith("backdrop=") -> backdrop = RgbColor.parseOrNull(option.substringAfter('='))
            else -> diagnostics += RecipeDiagnostic(line, "unknown caption option '$option'")
        }
    }
    return CaptionSpec(
        sizePx = sizePx,
        band = band,
        maxLines = maxLines.coerceIn(1, 4),
        karaoke = karaoke,
        color = color,
        backdropColor = backdrop,
    )
}

private fun parseMotion(
    value: String,
    existing: MotionSpec,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): MotionSpec {
    var easings = existing.easings
    var moments = existing.authoredMoments
    var reduced = existing.hasReducedMotionVariant
    var ambient = existing.ambientLoop
    var pendingKind: EasingKind? = null
    var pendingTarget = "scene"
    var pendingDeclared = false
    var pendingDuration = 450
    for (option in value.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
        when {
            option.startsWith("easing=") -> {
                pendingKind = EasingKind.parseOrNull(option.substringAfter('='))
                if (pendingKind == null) {
                    diagnostics += RecipeDiagnostic(line, "unknown easing '${option.substringAfter('=')}'")
                }
            }
            option.startsWith("target=") -> pendingTarget = option.substringAfter('=')
            option == "declared" -> pendingDeclared = true
            option.startsWith("duration=") ->
                pendingDuration = option.substringAfter('=').toIntOrNull() ?: pendingDuration
            option.startsWith("moments=") ->
                moments = option.substringAfter('=').toIntOrNull() ?: moments
            option == "reduced-motion" -> reduced = true
            option == "ambient" -> ambient = true
            else -> diagnostics += RecipeDiagnostic(line, "unknown motion option '$option'")
        }
    }
    if (pendingKind != null) {
        easings = easings +
            EasingUse(
                kind = pendingKind,
                targetId = pendingTarget,
                declaredInRecipe = pendingDeclared,
                durationMs = pendingDuration,
            )
    }
    return MotionSpec(
        easings = easings,
        authoredMoments = moments,
        hasReducedMotionVariant = reduced,
        ambientLoop = ambient,
    )
}

private fun parseBackground(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): BackgroundSpec {
    val tokens = value.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val kindName = tokens.firstOrNull()?.lowercase() ?: "solid"
    var gradient: GradientSpec? = null
    var cell = 0
    var declaredMeasurement = false
    for (token in tokens.drop(1)) {
        when {
            token.startsWith("gradient=") -> {
                val stops =
                    token
                        .substringAfter('=')
                        .split("..")
                        .mapNotNull { RgbColor.parseOrNull(it) }
                if (stops.size >= 2) gradient = GradientSpec(stops)
            }
            token.startsWith("cell=") -> cell = token.substringAfter('=').toIntOrNull() ?: 0
            token == "measurement" -> declaredMeasurement = true
            else -> diagnostics += RecipeDiagnostic(line, "unknown background option '$token'")
        }
    }
    val kind =
        when (kindName) {
            "solid" -> BackgroundKind.SOLID
            "gradient" -> BackgroundKind.GRADIENT
            "grid" ->
                if (declaredMeasurement) {
                    BackgroundKind.GRID_MEASUREMENT
                } else {
                    BackgroundKind.GRID_DECORATIVE
                }
            "grid-measurement" -> BackgroundKind.GRID_MEASUREMENT
            "pattern" -> BackgroundKind.PATTERN
            "image" -> BackgroundKind.IMAGE
            "canvas", "procedural" -> BackgroundKind.CANVAS_PROCEDURAL
            else -> {
                diagnostics += RecipeDiagnostic(line, "unknown background kind '$kindName'")
                BackgroundKind.SOLID
            }
        }
    if (kind == BackgroundKind.GRADIENT && gradient == null) {
        diagnostics += RecipeDiagnostic(line, "gradient background needs gradient=#111111..#222222")
        return BackgroundSpec(kind = BackgroundKind.SOLID)
    }
    return BackgroundSpec(
        kind = kind,
        gradient = gradient,
        gridDeclaredAsMeasurement = declaredMeasurement || kind == BackgroundKind.GRID_MEASUREMENT,
        gridCellPx = cell,
    )
}

private fun parseContainers(
    value: String,
    line: Int,
    diagnostics: MutableList<RecipeDiagnostic>,
): ContainerNode {
    // `card > card` builds a chain; `card, group` builds siblings under root.
    // `icon-tile-above-title` marks the tile pattern on its node.
    val chainParts = value.split('>').map { it.trim() }.filter { it.isNotEmpty() }

    fun nodeFor(
        spec: String,
        depth: Int,
    ): ContainerNode {
        val tokens = spec.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val kindName = tokens.firstOrNull()?.lowercase() ?: "group"
        val kind =
            when (kindName) {
                "card" -> ContainerKind.CARD
                "panel" -> ContainerKind.PANEL
                "icon-tile" -> ContainerKind.ICON_TILE
                "group" -> ContainerKind.GROUP
                "root" -> ContainerKind.SCENE_ROOT
                else -> {
                    diagnostics += RecipeDiagnostic(line, "unknown container kind '$kindName'")
                    ContainerKind.GROUP
                }
            }
        var radius = if (kind == ContainerKind.CARD) 24 else 0
        var aboveTitle = false
        var titleId: String? = null
        for (token in tokens.drop(1)) {
            when {
                token == "icon-tile-above-title" -> aboveTitle = true
                token.startsWith("radius=") -> radius = token.substringAfter('=').toIntOrNull() ?: radius
                token.startsWith("title=") -> titleId = token.substringAfter('=')
                else -> diagnostics += RecipeDiagnostic(line, "unknown container option '$token'")
            }
        }
        return ContainerNode(
            id = "$kindName-$depth",
            kind = kind,
            cornerRadiusPx = radius,
            iconTileAboveTitle = aboveTitle,
            titleId = titleId,
        )
    }
    if (chainParts.size == 1 && chainParts[0].contains(',')) {
        val siblings =
            chainParts[0].split(',').mapIndexed { index, spec ->
                nodeFor(spec.trim(), index + 1)
            }
        return ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT, children = siblings)
    }
    var node: ContainerNode? = null
    for (index in chainParts.indices.reversed()) {
        val built = nodeFor(chainParts[index], index + 1)
        node = if (node == null) built else built.copy(children = listOf(node))
    }
    val chain = node ?: ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT)
    return if (chain.kind == ContainerKind.SCENE_ROOT) {
        chain
    } else {
        ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT, children = listOf(chain))
    }
}

/**
 * Writes a design back to the recipe text format. Round-tripping a parsed
 * recipe preserves everything the checker reads, which is what lets the
 * CLI print an adjusted design for the author to keep.
 */
public fun renderRecipe(design: VideoDesign): String =
    buildString {
        appendLine("video: ${design.id}")
        appendLine("account: ${design.accountId}")
        appendLine("canvas: ${design.canvas.width}x${design.canvas.height}")
        appendLine("palette: ${renderPalette(design.palette)}")
        appendLine("typography: ${renderTypography(design.typography)}")
        for (waiver in design.waivers) {
            appendLine("waiver: ${renderWaiver(waiver)}")
        }
        for (scene in design.scenes) {
            appendLine()
            appendLine("scene: ${scene.id} duration=${scene.durationMs}")
            scene.idea?.let { appendLine("  idea: $it") }
            scene.proofBeat?.let { appendLine("  beat: $it") }
            scene.hookText?.let { appendLine("  hook: $it") }
            scene.palette?.let { appendLine("  palette: ${renderPalette(it)}") }
            scene.typography?.let { appendLine("  typography: ${renderTypography(it)}") }
            for (text in scene.texts) {
                appendLine("  text: ${renderText(text)}")
            }
            scene.captions?.let { captions ->
                appendLine(
                    "  caption: size=${captions.sizePx} " +
                        "band=${captions.band.x},${captions.band.y},${captions.band.width},${captions.band.height} " +
                        "lines=${captions.maxLines} color=${captions.color.toHex()}" +
                        if (captions.karaoke) " karaoke" else " no-karaoke",
                )
            }
            for (use in scene.motion.easings) {
                appendLine(
                    "  motion: easing=${use.kind.name.lowercase().replace('_', '-')} " +
                        "target=${use.targetId} duration=${use.durationMs}" +
                        if (use.declaredInRecipe) " declared" else "",
                )
            }
            appendLine(
                "  motion: moments=${scene.motion.authoredMoments}" +
                    if (scene.motion.hasReducedMotionVariant) " reduced-motion" else "",
            )
            appendLine("  background: ${renderBackground(scene.background)}")
            renderContainers(scene.containers)?.let { appendLine("  containers: $it") }
            appendLine("end")
        }
    }.trimEnd()

private fun renderPalette(palette: Palette): String =
    palette.colors.joinToString(", ") { entry ->
        val roleSuffix =
            when (entry.role) {
                ColorRole.BACKGROUND, ColorRole.INK, ColorRole.ACCENT, ColorRole.NEUTRAL -> ""
                ColorRole.EXTRA -> " extra"
            }
        "${entry.name} ${entry.color.toHex()}$roleSuffix"
    }

private fun renderTypography(typography: Typography): String =
    "display=${typography.displayFont}, body=${typography.bodyFont}, mono=${typography.monoFont}, " +
        "display-size=${typography.displaySizePx}, support-size=${typography.supportSizePx}, " +
        "caption-size=${typography.captionSizePx}, display-weight=${typography.displayWeight}, " +
        "body-weight=${typography.bodyWeight}"

private fun renderWaiver(waiver: Waiver): String {
    val scope =
        when (val value = waiver.scope) {
            WaiverScope.Video -> ""
            is WaiverScope.SceneScope -> " scene=${value.sceneId}"
            is WaiverScope.ElementScope -> " scene=${value.sceneId} element=${value.elementId}"
        }
    return "${waiver.ruleId}$scope reason=${waiver.reason}"
}

private fun renderText(text: TextElement): String =
    buildString {
        append(
            text.role.name
                .lowercase()
                .replace('_', '-'),
        )
        append(" \"")
        append(text.text.replace('"', '\''))
        append("\" id=${text.id} size=${text.sizePx} color=${text.color.toHex()}")
        append(" font=${text.fontFamily.replace(' ', '_')}")
        if (text.bold) append(" bold")
        if (text.uppercase) append(" uppercase")
        if (text.letterSpacingEm != 0.0) append(" tracking=${text.letterSpacingEm}")
        text.gradient?.let { gradient ->
            append(" gradient=${gradient.stops.joinToString("..") { it.toHex() }}")
        }
        text.bounds?.let { bounds ->
            append(" bounds=${bounds.x},${bounds.y},${bounds.width},${bounds.height}")
        }
    }

private fun renderBackground(background: BackgroundSpec): String =
    when (background.kind) {
        BackgroundKind.SOLID -> "solid"
        BackgroundKind.GRADIENT ->
            "gradient gradient=${background.gradient?.stops?.joinToString("..") { it.toHex() }}"
        BackgroundKind.GRID_DECORATIVE -> "grid cell=${background.gridCellPx}"
        BackgroundKind.GRID_MEASUREMENT -> "grid-measurement cell=${background.gridCellPx} measurement"
        BackgroundKind.PATTERN -> "pattern"
        BackgroundKind.IMAGE -> "image"
        BackgroundKind.CANVAS_PROCEDURAL -> "canvas"
    }

private fun renderContainers(root: ContainerNode): String? {
    val children = root.children
    if (children.isEmpty()) return null

    fun spec(node: ContainerNode): String {
        val name =
            node.kind.name
                .lowercase()
                .replace('_', '-')
        val extras =
            buildString {
                if (node.cornerRadiusPx > 0) append(" radius=${node.cornerRadiusPx}")
                if (node.iconTileAboveTitle) append(" icon-tile-above-title")
                node.titleId?.let { append(" title=$it") }
            }
        return name + extras
    }

    fun chain(node: ContainerNode): String =
        if (node.children.size == 1) {
            "${spec(node)} > ${chain(node.children[0])}"
        } else {
            spec(node)
        }
    return if (children.size == 1) {
        chain(children[0])
    } else {
        children.joinToString(", ") { spec(it) }
    }
}
