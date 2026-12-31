package com.rotalex.videostudio.core.engine.storyboard

/**
 * Production breakdown sheets: the classic assistant-director pass that
 * tags every scene with cast, props, wardrobe, set dressing, sound and
 * visual-effect cues, then builds day-out-of-days style matrices.
 *
 * Extraction is keyword based (Spanish + English) over action text plus
 * explicit declarations, deterministic and auditable: every tagged item
 * records the scene and the matched cue so a human can prune false
 * positives. For the deterministic factory, the same sheets drive asset
 * generation checklists (backgrounds, props, SFX) per scene.
 */

/** Breakdown element categories (standard production breakdown). */
enum class BreakdownCategory(
    val label: String,
) {
    CAST("cast"),
    PROP("props"),
    WARDROBE("wardrobe"),
    SET_DRESSING("set-dressing"),
    SOUND("sound"),
    MUSIC("music"),
    VFX("vfx"),
    PRACTICAL_LIGHT("practical-light"),
    VEHICLE("vehicle"),
    ANIMAL("animal"),
    FOOD("food"),
    SPECIAL_EQUIPMENT("special-equipment"),
}

/** One tagged element in one scene. */
data class TaggedElement(
    val category: BreakdownCategory,
    val name: String,
    val sceneNumber: Int,
    val cue: String,
    val explicit: Boolean = false,
)

/** Breakdown sheet for one scene. */
data class SceneSheet(
    val sceneNumber: Int,
    val heading: String,
    val locationKey: String,
    val timeOfDay: TimeOfDay,
    val elements: List<TaggedElement>,
) {
    fun byCategory(category: BreakdownCategory): List<TaggedElement> = elements.filter { it.category == category }

    val cast: List<String>
        get() = byCategory(BreakdownCategory.CAST).map { it.name }.distinct()
}

/** Whole-script breakdown sheets plus matrices. */
data class AssetPlan(
    val sheets: List<SceneSheet>,
    val elements: List<TaggedElement>,
) {
    /** Distinct element names per category, sorted. */
    fun inventory(category: BreakdownCategory): List<String> =
        elements
            .filter { it.category == category }
            .map { it.name }
            .distinct()
            .sorted()

    /** Day-out-of-days: element name -> scene numbers where it appears. */
    fun matrix(category: BreakdownCategory): Map<String, List<Int>> {
        val result = sortedMapOf<String, MutableList<Int>>()
        for (element in elements) {
            if (element.category != category) continue
            val scenes = result.getOrPut(element.name) { mutableListOf() }
            if (element.sceneNumber !in scenes) scenes.add(element.sceneNumber)
        }
        return result.mapValues { it.value.sorted() }
    }

    /** Elements appearing in exactly one scene (rental/one-off flags). */
    fun singleUseElements(): List<TaggedElement> {
        val counts =
            elements
                .groupingBy { it.category to it.name }
                .eachCount()
        return elements
            .filter {
                counts[it.category to it.name] == 1 &&
                    it.category != BreakdownCategory.CAST
            }.distinctBy { it.category to it.name }
            .sortedWith(compareBy({ it.category.name }, { it.name }))
    }
}

object AssetPlanner {
    // Keyword cues per category. Matched as whole words, case-insensitive,
    // against action text. Spanish first (factory language), English too.
    private val cues: Map<BreakdownCategory, List<String>> =
        mapOf(
            BreakdownCategory.PROP to
                listOf(
                    "libreta",
                    "cuaderno",
                    "caja",
                    "llave",
                    "llaves",
                    "teléfono",
                    "telefono",
                    "celular",
                    "computadora",
                    "laptop",
                    "libro",
                    "carta",
                    "sobre",
                    "mochila",
                    "bolso",
                    "reloj",
                    "gafas",
                    "lentes",
                    "paraguas",
                    "taza",
                    "vaso",
                    "botella",
                    "cuchillo",
                    "tijeras",
                    "martillo",
                    "destornillador",
                    "cámara",
                    "camara",
                    "micrófono",
                    "microfono",
                    "auriculares",
                    "notebook",
                    "key",
                    "phone",
                    "book",
                    "letter",
                    "bag",
                    "watch",
                    "glasses",
                    "umbrella",
                    "cup",
                    "bottle",
                    "knife",
                    "camera",
                    "headphones",
                ),
            BreakdownCategory.WARDROBE to
                listOf(
                    "pijama",
                    "vestido",
                    "traje",
                    "abrigo",
                    "campera",
                    "chaqueta",
                    "sombrero",
                    "gorra",
                    "bufanda",
                    "guantes",
                    "zapatos",
                    "zapatillas",
                    "uniforme",
                    "delantal",
                    "corbata",
                    "pajamas",
                    "dress",
                    "suit",
                    "coat",
                    "jacket",
                    "hat",
                    "scarf",
                    "gloves",
                    "shoes",
                    "uniform",
                    "apron",
                    "tie",
                ),
            BreakdownCategory.SET_DRESSING to
                listOf(
                    "mesa",
                    "silla",
                    "sofá",
                    "sofa",
                    "escritorio",
                    "estantería",
                    "estanteria",
                    "lámpara",
                    "lampara",
                    "espejo",
                    "cuadro",
                    "alfombra",
                    "cortina",
                    "planta",
                    "reloj de pared",
                    "table",
                    "chair",
                    "desk",
                    "shelf",
                    "lamp",
                    "mirror",
                    "painting",
                    "rug",
                    "curtain",
                    "plant",
                ),
            BreakdownCategory.SOUND to
                listOf(
                    "timbre",
                    "alarma",
                    "sirena",
                    "trueno",
                    "lluvia",
                    "viento",
                    "portazo",
                    "golpe",
                    "campana",
                    "teléfono suena",
                    "telefono suena",
                    "doorbell",
                    "alarm",
                    "siren",
                    "thunder",
                    "rain",
                    "wind",
                    "slam",
                    "bell",
                    "phone rings",
                ),
            BreakdownCategory.MUSIC to
                listOf(
                    "música",
                    "musica",
                    "canción",
                    "cancion",
                    "guitarra",
                    "piano",
                    "radio",
                    "music",
                    "song",
                    "guitar",
                ),
            BreakdownCategory.VFX to
                listOf(
                    "explosión",
                    "explosion",
                    "humo",
                    "fuego",
                    "chispas",
                    "destello",
                    "relámpago",
                    "relampago",
                    "niebla",
                    "polvo",
                    "smoke",
                    "fire",
                    "sparks",
                    "flash",
                    "lightning",
                    "fog",
                ),
            BreakdownCategory.PRACTICAL_LIGHT to
                listOf(
                    "vela",
                    "velas",
                    "linterna",
                    "neón",
                    "neon",
                    "foco",
                    "candle",
                    "flashlight",
                    "bulb",
                ),
            BreakdownCategory.VEHICLE to
                listOf(
                    "auto",
                    "coche",
                    "moto",
                    "bicicleta",
                    "tren",
                    "colectivo",
                    "camión",
                    "camion",
                    "car",
                    "motorcycle",
                    "bicycle",
                    "train",
                    "bus",
                    "truck",
                ),
            BreakdownCategory.ANIMAL to
                listOf(
                    "perro",
                    "gato",
                    "pájaro",
                    "pajaro",
                    "caballo",
                    "dog",
                    "cat",
                    "bird",
                    "horse",
                ),
            BreakdownCategory.FOOD to
                listOf(
                    "café",
                    "cafe",
                    "té",
                    "pan",
                    "fruta",
                    "manzana",
                    "pizza",
                    "sopa",
                    "coffee",
                    "tea",
                    "bread",
                    "apple",
                    "soup",
                ),
            BreakdownCategory.SPECIAL_EQUIPMENT to
                listOf(
                    "grúa",
                    "grua",
                    "dron",
                    "drone",
                    "steadicam",
                    "trípode",
                    "tripode",
                    "pantalla verde",
                    "green screen",
                    "crane",
                ),
        )

    /**
     * Builds the asset plan for a script. Cast comes from speaking
     * characters plus action mentions; other categories from keyword
     * cues; [explicit] declarations are merged and marked explicit.
     */
    fun plan(
        script: Script,
        explicit: List<TaggedElement> = emptyList(),
        data: ContinuityData = ContinuityData(),
    ): AssetPlan {
        val all = mutableListOf<TaggedElement>()
        val sheets =
            script.scenes.map { scene ->
                val elements = mutableListOf<TaggedElement>()
                // Cast: speakers + mentioned characters.
                val castNames = LinkedHashSet<String>()
                castNames.addAll(scene.speakingCharacters)
                for (character in script.characters) {
                    if (scene.actionElements.any {
                            ContinuityChecker.mentionsName(it.text, character)
                        }
                    ) {
                        castNames.add(character)
                    }
                }
                for (name in castNames) {
                    elements.add(
                        TaggedElement(
                            BreakdownCategory.CAST,
                            name,
                            scene.number,
                            "speaking/mentioned",
                        ),
                    )
                }
                // Keyword categories over action text.
                val actionText = scene.actionText()
                for ((category, words) in cues) {
                    for (word in words) {
                        if (containsWord(actionText, word)) {
                            elements.add(
                                TaggedElement(
                                    category,
                                    normalizeName(word),
                                    scene.number,
                                    word,
                                ),
                            )
                        }
                    }
                }
                // Declared props in their introduction/usage scenes.
                for (prop in data.props) {
                    val usage =
                        data.propUsage[prop.key]
                            ?: ContinuityChecker.scenesMentioning(script, prop.name)
                    if (scene.number == prop.introducedInScene ||
                        scene.number in usage
                    ) {
                        elements.add(
                            TaggedElement(
                                BreakdownCategory.PROP,
                                normalizeName(prop.name),
                                scene.number,
                                "declared prop",
                                explicit = true,
                            ),
                        )
                    }
                }
                // Wardrobe states effective in this scene.
                for (character in castNames) {
                    val wardrobe =
                        ContinuityChecker.wardrobeAt(
                            data,
                            character,
                            scene.number,
                        )
                    if (wardrobe != null) {
                        elements.add(
                            TaggedElement(
                                BreakdownCategory.WARDROBE,
                                normalizeName(wardrobe),
                                scene.number,
                                "wardrobe of $character",
                                explicit = true,
                            ),
                        )
                    }
                }
                elements.addAll(explicit.filter { it.sceneNumber == scene.number })
                val deduped =
                    elements
                        .distinctBy {
                            Triple(it.category, it.name, it.sceneNumber)
                        }.sortedWith(compareBy({ it.category.name }, { it.name }))
                all.addAll(deduped)
                SceneSheet(
                    sceneNumber = scene.number,
                    heading = scene.heading.render(),
                    locationKey = scene.heading.locationKey,
                    timeOfDay = scene.heading.timeOfDay,
                    elements = deduped,
                )
            }
        return AssetPlan(sheets = sheets, elements = all)
    }

    /** Whole-word/phrase containment, case-insensitive, accent-sensitive. */
    fun containsWord(
        text: String,
        word: String,
    ): Boolean {
        if (text.isEmpty() || word.isEmpty()) return false
        val pattern =
            Regex(
                """(?i)(?<![\p{L}])""" + Regex.escape(word) + """(?![\p{L}])""",
            )
        return pattern.containsMatchIn(text)
    }

    /** Canonical element name: lowercase, single spaces. */
    fun normalizeName(name: String): String = name.lowercase().replace(Regex("\\s+"), " ").trim()

    /** Breakdown sheets as CSV (one row per tagged element). */
    fun sheetsCsv(plan: AssetPlan): String {
        val rows =
            plan.elements
                .sortedWith(
                    compareBy(
                        { it.sceneNumber },
                        { it.category.name },
                        { it.name },
                    ),
                ).map { element ->
                    listOf(
                        element.sceneNumber.toString(),
                        element.category.label,
                        element.name,
                        element.cue,
                        if (element.explicit) "explicit" else "inferred",
                    )
                }
        return Csv.write(
            listOf("scene", "category", "element", "cue", "source"),
            rows,
        )
    }

    /** Day-out-of-days matrix as Markdown for one category. */
    fun matrixMarkdown(
        plan: AssetPlan,
        category: BreakdownCategory,
        sceneNumbers: List<Int>,
    ): String {
        val matrix = plan.matrix(category)
        val header =
            listOf(category.label) +
                sceneNumbers.map { it.toString() }
        val rows =
            matrix.entries.sortedBy { it.key }.map { (name, scenes) ->
                listOf(name) +
                    sceneNumbers.map { scene ->
                        if (scene in scenes) "●" else ""
                    }
            }
        return Markdown.table(header, rows)
    }

    /**
     * Asset checklist findings: categories with many single-use items,
     * scenes with no cast, sound cues without a sound plan, etc.
     */
    fun planFindings(
        plan: AssetPlan,
        script: Script,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (sheet in plan.sheets) {
            if (sheet.cast.isEmpty()) {
                findings.add(
                    Finding(
                        "scene-without-cast",
                        Severity.INFO,
                        "Scene ${sheet.sceneNumber} (${sheet.heading}) has " +
                            "no cast tagged; confirm it is a pure " +
                            "establishing/insert scene",
                        sheet.sceneNumber,
                    ),
                )
            }
        }
        val singleUse = plan.singleUseElements()
        val singleProps =
            singleUse.count {
                it.category == BreakdownCategory.PROP
            }
        if (singleProps >= 5) {
            findings.add(
                Finding(
                    "many-single-use-props",
                    Severity.INFO,
                    "$singleProps props appear in exactly one scene; " +
                        "check the asset budget",
                    0,
                ),
            )
        }
        val vfxScenes =
            plan
                .matrix(BreakdownCategory.VFX)
                .values
                .flatten()
                .distinct()
        if (vfxScenes.size > script.sceneCount / 2 &&
            script.sceneCount >= 4
        ) {
            findings.add(
                Finding(
                    "vfx-heavy",
                    Severity.INFO,
                    "VFX cues in ${vfxScenes.size} of " +
                        "${script.sceneCount} scenes",
                    0,
                ),
            )
        }
        return findings
    }

    /** Estimated distinct assets to produce, by category. */
    fun assetCounts(plan: AssetPlan): Map<BreakdownCategory, Int> =
        BreakdownCategory.entries
            .associateWith { category ->
                plan.inventory(category).size
            }.filterValues { it > 0 }
}
