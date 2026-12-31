package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.abs
import kotlin.math.round

/**
 * Core storyboard domain model.
 *
 * Everything in this package is a pure value: no wall clock, no ambient
 * randomness, no I/O. Time is always a parameter measured in seconds
 * (Double, deterministic rounding at export boundaries). Identifiers are
 * plain strings validated by [StoryboardIds] so the model serializes
 * trivially to JSON/CSV/Markdown without a code generator.
 */

/** Deterministic rounding used at every export / report boundary. */
object StoryboardMath {
    /** Rounds to [decimals] places, half away from zero, -0.0 normalized. */
    fun roundTo(
        value: Double,
        decimals: Int,
    ): Double {
        require(decimals in 0..9) { "decimals out of range: $decimals" }
        var factor = 1.0
        repeat(decimals) { factor *= 10.0 }
        val r = round(value * factor) / factor
        return if (r == 0.0) 0.0 else r
    }

    fun seconds2(value: Double): Double = roundTo(value, 2)

    fun seconds3(value: Double): Double = roundTo(value, 3)

    /** Clamps [value] into [min]..[max]; NaN maps to [min]. */
    fun clamp(
        value: Double,
        min: Double,
        max: Double,
    ): Double {
        require(min <= max) { "min > max" }
        if (value.isNaN()) return min
        return value.coerceIn(min, max)
    }

    /** Linear interpolation; [t] is clamped to 0..1. */
    fun lerp(
        a: Double,
        b: Double,
        t: Double,
    ): Double = a + (b - a) * clamp(t, 0.0, 1.0)

    /** Inverse lerp; returns 0 when the interval is degenerate. */
    fun inverseLerp(
        a: Double,
        b: Double,
        value: Double,
    ): Double {
        if (abs(b - a) < 1e-12) return 0.0
        return clamp((value - a) / (b - a), 0.0, 1.0)
    }

    /** Mean of [values], 0.0 for an empty list. */
    fun mean(values: List<Double>): Double = if (values.isEmpty()) 0.0 else values.sum() / values.size

    /** Median of [values], 0.0 for an empty list. Input is not mutated. */
    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    /** Population standard deviation, 0.0 for fewer than two values. */
    fun stdDev(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = mean(values)
        var acc = 0.0
        for (v in values) acc += (v - m) * (v - m)
        return kotlin.math.sqrt(acc / values.size)
    }

    /** Nearest-rank percentile, [p] in 0..100. */
    fun percentile(
        values: List<Double>,
        p: Double,
    ): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val rank =
            kotlin.math
                .ceil(clamp(p, 0.0, 100.0) / 100.0 * sorted.size)
                .toInt()
                .coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /** Formats seconds as `m:ss.t` (or `h:mm:ss.t` past one hour). */
    fun formatTimecode(seconds: Double): String {
        val total = if (seconds.isNaN() || seconds < 0) 0.0 else seconds
        val tenths = round(total * 10).toLong()
        val t = (tenths % 10).toInt()
        val s = ((tenths / 10) % 60).toInt()
        val m = ((tenths / 600) % 60).toInt()
        val h = (tenths / 36000).toInt()
        val ss = s.toString().padStart(2, '0')
        return if (h > 0) {
            "$h:${m.toString().padStart(2, '0')}:$ss.$t"
        } else {
            "$m:$ss.$t"
        }
    }

    /** Parses `m:ss`, `m:ss.t` or plain seconds; null when malformed. */
    fun parseTimecode(text: String): Double? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(":")
        if (parts.size > 3) return null
        var total = 0.0
        for ((i, part) in parts.withIndex()) {
            val v = part.toDoubleOrNull() ?: return null
            if (v < 0) return null
            if (i > 0 && v >= 60.0) return null
            total = total * 60.0 + v
        }
        return total
    }
}

/** Identifier rules shared by scenes, beats, shots and panels. */
object StoryboardIds {
    private val pattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

    fun isValid(id: String): Boolean = id.length in 1..64 && pattern.matches(id)

    fun requireValid(
        id: String,
        what: String = "id",
    ): String {
        require(isValid(id)) { "invalid $what: '$id'" }
        return id
    }

    /** Slugifies free text into a valid id, falling back to [fallback]. */
    fun slugify(
        text: String,
        fallback: String = "item",
    ): String {
        val sb = StringBuilder()
        var lastDash = true
        for (ch in text.lowercase()) {
            val c =
                when (ch) {
                    'á', 'à', 'ä' -> 'a'
                    'é', 'è', 'ë' -> 'e'
                    'í', 'ì', 'ï' -> 'i'
                    'ó', 'ò', 'ö' -> 'o'
                    'ú', 'ù', 'ü' -> 'u'
                    'ñ' -> 'n'
                    else -> ch
                }
            if (c in 'a'..'z' || c in '0'..'9') {
                sb.append(c)
                lastDash = false
            } else if (!lastDash) {
                sb.append('-')
                lastDash = true
            }
        }
        val slug =
            sb
                .toString()
                .trim('-')
                .take(64)
                .trim('-')
        return if (slug.isEmpty()) fallback else slug
    }

    /** Scene id convention: `sc001`, `sc002`, ... (1-based). */
    fun sceneId(number: Int): String {
        require(number >= 1) { "scene number must be >= 1" }
        return "sc" + number.toString().padStart(3, '0')
    }

    /** Beat id convention: `sc001-b02`. */
    fun beatId(
        sceneNumber: Int,
        beatIndex: Int,
    ): String {
        require(beatIndex >= 1) { "beat index must be >= 1" }
        return sceneId(sceneNumber) + "-b" + beatIndex.toString().padStart(2, '0')
    }

    /** Shot id convention: `sc001-s03` plus optional letter suffix. */
    fun shotId(
        sceneNumber: Int,
        shotIndex: Int,
        suffix: String = "",
    ): String {
        require(shotIndex >= 1) { "shot index must be >= 1" }
        require(suffix.isEmpty() || suffix.all { it in 'A'..'Z' }) {
            "shot suffix must be uppercase letters"
        }
        return sceneId(sceneNumber) + "-s" +
            shotIndex.toString().padStart(2, '0') + suffix
    }

    /** Panel id convention: `p0001` in reading order. */
    fun panelId(index: Int): String {
        require(index >= 1) { "panel index must be >= 1" }
        return "p" + index.toString().padStart(4, '0')
    }
}

/** Interior/exterior marker of a scene heading. */
enum class SceneHeadingKind(
    val label: String,
) {
    INT("INT."),
    EXT("EXT."),
    INT_EXT("INT./EXT."),
    EST("EST."),
    UNKNOWN(""),
}

/** Time-of-day marker parsed from the tail of a scene heading. */
enum class TimeOfDay(
    val label: String,
) {
    DAY("DAY"),
    NIGHT("NIGHT"),
    DAWN("DAWN"),
    DUSK("DUSK"),
    MORNING("MORNING"),
    EVENING("EVENING"),
    CONTINUOUS("CONTINUOUS"),
    LATER("LATER"),
    SAME("SAME"),
    UNKNOWN(""),
    ;

    /** True when the scene is lit as night for continuity purposes. */
    val isNightLike: Boolean get() = this == NIGHT || this == DUSK

    /** True when this marker inherits the previous scene's time. */
    val inheritsPrevious: Boolean
        get() = this == CONTINUOUS || this == SAME || this == LATER
}

/**
 * Parsed scene heading, e.g. `INT. KITCHEN - NIGHT`.
 * [location] is normalized uppercase; [raw] keeps the source line.
 */
data class SceneHeading(
    val kind: SceneHeadingKind,
    val location: String,
    val timeOfDay: TimeOfDay,
    val raw: String,
) {
    /** Canonical one-line rendering, e.g. `INT. KITCHEN - NIGHT`. */
    fun render(): String {
        val sb = StringBuilder()
        if (kind != SceneHeadingKind.UNKNOWN) sb.append(kind.label).append(' ')
        sb.append(location)
        if (timeOfDay != TimeOfDay.UNKNOWN) sb.append(" - ").append(timeOfDay.label)
        return sb.toString()
    }

    /** Location key used for grouping/scheduling (case/space normalized). */
    val locationKey: String
        get() = location.uppercase().replace(Regex("\\s+"), " ").trim()
}

/** Kind of a single script element inside a scene. */
enum class ElementKind {
    ACTION,
    DIALOGUE,
    PARENTHETICAL,
    TRANSITION,
    NOTE,
    LYRIC,
    CENTERED,
    SECTION,
    SYNOPSIS,
}

/**
 * One element of a scene. [character] is set for DIALOGUE/PARENTHETICAL.
 * [lineNumber] is 1-based in the source text, 0 when synthesized.
 */
data class ScriptElement(
    val kind: ElementKind,
    val text: String,
    val character: String? = null,
    val lineNumber: Int = 0,
) {
    val wordCount: Int get() = TextMetrics.wordCount(text)
    val isSpoken: Boolean get() = kind == ElementKind.DIALOGUE || kind == ElementKind.LYRIC
}

/** Word/sentence metrics shared by timing and analysis. Pure functions. */
object TextMetrics {
    private val wordRegex = Regex("[\\p{L}\\p{N}]+(?:['’\\-][\\p{L}\\p{N}]+)*")

    fun words(text: String): List<String> = wordRegex.findAll(text).map { it.value }.toList()

    fun wordCount(text: String): Int = wordRegex.findAll(text).count()

    /** Sentences split on terminal punctuation; never returns empty parts. */
    fun sentences(text: String): List<String> =
        text
            .split(Regex("(?<=[.!?…])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun sentenceCount(text: String): Int = sentences(text).size

    /** Characters excluding whitespace. */
    fun nonSpaceChars(text: String): Int = text.count { !it.isWhitespace() }

    /** Uppercase ratio over letters; 0.0 when there are no letters. */
    fun uppercaseRatio(text: String): Double {
        var letters = 0
        var upper = 0
        for (ch in text) {
            if (ch.isLetter()) {
                letters++
                if (ch.isUpperCase()) upper++
            }
        }
        return if (letters == 0) 0.0 else upper.toDouble() / letters
    }

    /** True when [text] has letters and all of them are uppercase. */
    fun isAllCaps(text: String): Boolean {
        var sawLetter = false
        for (ch in text) {
            if (ch.isLetter()) {
                sawLetter = true
                if (ch.isLowerCase()) return false
            }
        }
        return sawLetter
    }

    /** Normalized character name: uppercase, single spaces, no extension. */
    fun normalizeCharacterName(raw: String): String {
        var name = raw.trim()
        // Strip parenthetical extension such as (V.O.) or (CONT'D).
        val paren = name.indexOf('(')
        if (paren > 0) name = name.substring(0, paren).trim()
        name = name.removeSuffix("^").trim()
        return name.uppercase().replace(Regex("\\s+"), " ")
    }

    /** Extension of a character cue, e.g. `V.O.` from `NARRATOR (V.O.)`. */
    fun characterExtension(raw: String): String? {
        val open = raw.indexOf('(')
        val close = raw.lastIndexOf(')')
        if (open < 0 || close <= open) return null
        val ext = raw.substring(open + 1, close).trim().uppercase()
        return ext.ifEmpty { null }
    }

    /** True for voice-over / off-screen extensions. */
    fun isVoiceExtension(extension: String?): Boolean {
        if (extension == null) return false
        val e = extension.replace(".", "").replace(" ", "")
        return e == "VO" ||
            e == "OS" ||
            e == "OC" ||
            e == "VOS" ||
            e.startsWith("VOICE")
    }
}

/**
 * A scene: heading plus ordered elements. [number] is 1-based in script
 * order; [explicitNumber] keeps a `#12#` scene number from the source.
 */
data class Scene(
    val number: Int,
    val heading: SceneHeading,
    val elements: List<ScriptElement>,
    val explicitNumber: String? = null,
    val startLine: Int = 0,
) {
    init {
        require(number >= 1) { "scene number must be >= 1" }
    }

    val id: String get() = StoryboardIds.sceneId(number)

    /** Display number: explicit when present, else the ordinal. */
    val displayNumber: String get() = explicitNumber ?: number.toString()

    val dialogueElements: List<ScriptElement>
        get() = elements.filter { it.kind == ElementKind.DIALOGUE }

    val actionElements: List<ScriptElement>
        get() = elements.filter { it.kind == ElementKind.ACTION }

    /** Characters speaking in this scene, first-appearance order. */
    val speakingCharacters: List<String>
        get() {
            val seen = LinkedHashSet<String>()
            for (e in elements) {
                if (e.isSpoken && e.character != null) seen.add(e.character)
            }
            return seen.toList()
        }

    val dialogueWordCount: Int get() = dialogueElements.sumOf { it.wordCount }
    val actionWordCount: Int get() = actionElements.sumOf { it.wordCount }
    val totalWordCount: Int get() = elements.sumOf { it.wordCount }

    /** All spoken text joined with single spaces (narration source). */
    fun spokenText(): String =
        elements
            .filter { it.isSpoken }
            .joinToString(" ") { it.text.trim() }
            .replace(Regex("\\s+"), " ")
            .trim()

    /** All action text joined with single spaces. */
    fun actionText(): String =
        actionElements
            .joinToString(" ") { it.text.trim() }
            .replace(Regex("\\s+"), " ")
            .trim()

    /** Transition closing the scene, when the last element is one. */
    val closingTransition: String?
        get() =
            elements
                .lastOrNull()
                ?.takeIf { it.kind == ElementKind.TRANSITION }
                ?.text

    fun withElements(newElements: List<ScriptElement>): Scene = copy(elements = newElements)

    fun renumbered(newNumber: Int): Scene = copy(number = newNumber)
}

/** A whole script: title-page metadata plus ordered scenes. */
data class Script(
    val title: String,
    val author: String = "",
    val metadata: Map<String, String> = emptyMap(),
    val scenes: List<Scene> = emptyList(),
) {
    val sceneCount: Int get() = scenes.size

    /** Every speaking character, first-appearance order. */
    val characters: List<String>
        get() {
            val seen = LinkedHashSet<String>()
            for (scene in scenes) seen.addAll(scene.speakingCharacters)
            return seen.toList()
        }

    /** Distinct location keys, first-appearance order. */
    val locations: List<String>
        get() {
            val seen = LinkedHashSet<String>()
            for (scene in scenes) seen.add(scene.heading.locationKey)
            return seen.toList()
        }

    val dialogueWordCount: Int get() = scenes.sumOf { it.dialogueWordCount }
    val actionWordCount: Int get() = scenes.sumOf { it.actionWordCount }
    val totalWordCount: Int get() = scenes.sumOf { it.totalWordCount }

    fun sceneByNumber(number: Int): Scene? = scenes.firstOrNull { it.number == number }

    /** Scenes where [character] speaks (name normalized before lookup). */
    fun scenesWith(character: String): List<Scene> {
        val name = TextMetrics.normalizeCharacterName(character)
        return scenes.filter { name in it.speakingCharacters }
    }

    /** Scenes at [locationKey] (normalized the same way as headings). */
    fun scenesAt(locationKey: String): List<Scene> {
        val key = locationKey.uppercase().replace(Regex("\\s+"), " ").trim()
        return scenes.filter { it.heading.locationKey == key }
    }

    /** Returns a copy with scenes renumbered 1..n in current order. */
    fun renumbered(): Script = copy(scenes = scenes.mapIndexed { i, s -> s.renumbered(i + 1) })
}

/** Narrative function of a beat inside a scene or the whole piece. */
enum class BeatKind(
    val label: String,
) {
    HOOK("hook"),
    SETUP("setup"),
    INCITING("inciting"),
    ESCALATION("escalation"),
    CONFLICT("conflict"),
    REVEAL("reveal"),
    REVERSAL("reversal"),
    CLIMAX("climax"),
    RESOLUTION("resolution"),
    PAYOFF("payoff"),
    CALL_TO_ACTION("call-to-action"),
    TRANSITION_BEAT("transition"),
    EXPOSITION("exposition"),
    COMEDIC("comedic"),
    EMOTIONAL("emotional"),
    UNKNOWN("unknown"),
}

/**
 * A beat: the smallest planned story unit. [elementRange] indexes into the
 * scene's element list (inclusive). [intensity] is 0..10 for pacing curves.
 */
data class Beat(
    val id: String,
    val sceneNumber: Int,
    val indexInScene: Int,
    val kind: BeatKind,
    val summary: String,
    val elementRange: IntRange,
    val characters: List<String> = emptyList(),
    val intensity: Int = 5,
    val estimatedSeconds: Double = 0.0,
) {
    init {
        StoryboardIds.requireValid(id, "beat id")
        require(sceneNumber >= 1) { "sceneNumber must be >= 1" }
        require(intensity in 0..10) { "intensity must be 0..10" }
        require(estimatedSeconds >= 0.0) { "estimatedSeconds must be >= 0" }
    }
}

/** Shot scale, widest to tightest. [rank] orders coverage decisions. */
enum class ShotSize(
    val label: String,
    val rank: Int,
) {
    EXTREME_WIDE("EWS", 0),
    WIDE("WS", 1),
    FULL("FS", 2),
    MEDIUM_WIDE("MWS", 3),
    MEDIUM("MS", 4),
    MEDIUM_CLOSE_UP("MCU", 5),
    CLOSE_UP("CU", 6),
    EXTREME_CLOSE_UP("ECU", 7),
    INSERT("INSERT", 8),
    CUTAWAY("CUTAWAY", 9),
    ;

    val isWide: Boolean get() = rank <= 2
    val isTight: Boolean get() = rank >= 6

    companion object {
        fun fromLabel(label: String): ShotSize? = entries.firstOrNull { it.label == label.uppercase().trim() }
    }
}

/** Camera angle relative to the subject. */
enum class CameraAngle(
    val label: String,
) {
    EYE_LEVEL("eye-level"),
    HIGH("high"),
    LOW("low"),
    OVERHEAD("overhead"),
    DUTCH("dutch"),
    OVER_SHOULDER("over-shoulder"),
    POV("pov"),
    PROFILE("profile"),
    THREE_QUARTER("three-quarter"),
}

/** Camera movement during the shot. */
enum class CameraMovement(
    val label: String,
    val setupCost: Double,
) {
    STATIC("static", 1.0),
    PAN("pan", 1.1),
    TILT("tilt", 1.1),
    PUSH_IN("push-in", 1.4),
    PULL_OUT("pull-out", 1.4),
    TRACK("track", 1.8),
    DOLLY("dolly", 2.0),
    CRANE("crane", 2.6),
    HANDHELD("handheld", 1.2),
    WHIP_PAN("whip-pan", 1.3),
    ZOOM("zoom", 1.2),
    ORBIT("orbit", 2.2),
}

/** Screen direction for continuity (180-degree rule). */
enum class ScreenDirection {
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT,
    TOWARD_CAMERA,
    AWAY_FROM_CAMERA,
    STATIC,
    UNKNOWN,
    ;

    /** Opposite lateral direction, or itself for non-lateral values. */
    fun opposite(): ScreenDirection =
        when (this) {
            LEFT_TO_RIGHT -> RIGHT_TO_LEFT
            RIGHT_TO_LEFT -> LEFT_TO_RIGHT
            TOWARD_CAMERA -> AWAY_FROM_CAMERA
            AWAY_FROM_CAMERA -> TOWARD_CAMERA
            STATIC -> STATIC
            UNKNOWN -> UNKNOWN
        }

    val isLateral: Boolean
        get() = this == LEFT_TO_RIGHT || this == RIGHT_TO_LEFT
}

/**
 * One planned shot. [durationSeconds] is the planned screen time;
 * [dialogueText] is the spoken text covered by the shot, if any.
 */
data class Shot(
    val id: String,
    val sceneNumber: Int,
    val indexInScene: Int,
    val beatId: String? = null,
    val size: ShotSize = ShotSize.MEDIUM,
    val angle: CameraAngle = CameraAngle.EYE_LEVEL,
    val movement: CameraMovement = CameraMovement.STATIC,
    val lensMm: Int = 35,
    val durationSeconds: Double = 3.0,
    val subject: String = "",
    val description: String = "",
    val dialogueText: String = "",
    val characters: List<String> = emptyList(),
    val direction: ScreenDirection = ScreenDirection.UNKNOWN,
    val locationKey: String = "",
) {
    init {
        StoryboardIds.requireValid(id, "shot id")
        require(sceneNumber >= 1) { "sceneNumber must be >= 1" }
        require(lensMm in 8..400) { "lensMm out of range: $lensMm" }
        require(durationSeconds >= 0.0) { "durationSeconds must be >= 0" }
    }

    val dialogueWordCount: Int get() = TextMetrics.wordCount(dialogueText)

    /** Setup effort units: movement cost scaled by lens changes. */
    fun setupCost(previousLensMm: Int?): Double {
        var cost = movement.setupCost
        if (previousLensMm != null && previousLensMm != lensMm) cost += 0.35
        if (size == ShotSize.EXTREME_WIDE || size == ShotSize.EXTREME_CLOSE_UP) {
            cost += 0.2
        }
        return StoryboardMath.roundTo(cost, 3)
    }
}

/** Severity of a validation / continuity finding. */
enum class Severity {
    INFO,
    WARNING,
    ERROR,
}

/** One finding produced by a checker. [sceneNumber] 0 means whole script. */
data class Finding(
    val code: String,
    val severity: Severity,
    val message: String,
    val sceneNumber: Int = 0,
    val elementIndex: Int = -1,
    val shotId: String? = null,
) {
    init {
        require(code.isNotBlank()) { "finding code must not be blank" }
    }

    fun render(): String {
        val where =
            when {
                shotId != null -> "shot $shotId"
                sceneNumber > 0 && elementIndex >= 0 -> "scene $sceneNumber el $elementIndex"
                sceneNumber > 0 -> "scene $sceneNumber"
                else -> "script"
            }
        return "[$severity] $code ($where): $message"
    }
}

/** Aggregate result of a checker run. */
data class CheckReport(
    val findings: List<Finding>,
) {
    val errors: List<Finding> get() = findings.filter { it.severity == Severity.ERROR }
    val warnings: List<Finding> get() = findings.filter { it.severity == Severity.WARNING }
    val infos: List<Finding> get() = findings.filter { it.severity == Severity.INFO }
    val isClean: Boolean get() = errors.isEmpty() && warnings.isEmpty()
    val hasErrors: Boolean get() = errors.isNotEmpty()

    fun byCode(code: String): List<Finding> = findings.filter { it.code == code }

    fun countsByCode(): Map<String, Int> = findings.groupingBy { it.code }.eachCount().toSortedMap()

    /** Deterministic ordering: severity desc, scene, code, message. */
    fun sorted(): CheckReport =
        CheckReport(
            findings.sortedWith(
                compareByDescending<Finding> { it.severity.ordinal }
                    .thenBy { it.sceneNumber }
                    .thenBy { it.elementIndex }
                    .thenBy { it.code }
                    .thenBy { it.message },
            ),
        )

    operator fun plus(other: CheckReport): CheckReport = CheckReport(findings + other.findings)

    companion object {
        val EMPTY = CheckReport(emptyList())
    }
}

/** A named prop tracked for continuity. */
data class Prop(
    val name: String,
    val introducedInScene: Int,
    val description: String = "",
) {
    init {
        require(name.isNotBlank()) { "prop name must not be blank" }
        require(introducedInScene >= 1) { "introducedInScene must be >= 1" }
    }

    val key: String get() = name.uppercase().trim()
}

/** Wardrobe/appearance state of a character from a scene onward. */
data class AppearanceState(
    val character: String,
    val fromScene: Int,
    val wardrobe: String,
    val notes: String = "",
) {
    init {
        require(character.isNotBlank()) { "character must not be blank" }
        require(fromScene >= 1) { "fromScene must be >= 1" }
    }
}

/** Aspect ratio as a reduced fraction, e.g. 9:16 for vertical video. */
data class AspectRatio(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "aspect components must be > 0" }
    }

    val ratio: Double get() = width.toDouble() / height.toDouble()
    val isVertical: Boolean get() = height > width
    val isSquare: Boolean get() = width == height

    /** Reduced form, e.g. 1080x1920 -> 9:16. */
    fun reduced(): AspectRatio {
        val g = gcd(width, height)
        return AspectRatio(width / g, height / g)
    }

    /** Height for a given pixel width, rounded to the nearest even int. */
    fun heightForWidth(pxWidth: Int): Int {
        require(pxWidth > 0) { "pxWidth must be > 0" }
        val h = round(pxWidth / ratio).toInt()
        return if (h % 2 == 0) h else h + 1
    }

    /** Width for a given pixel height, rounded to the nearest even int. */
    fun widthForHeight(pxHeight: Int): Int {
        require(pxHeight > 0) { "pxHeight must be > 0" }
        val w = round(pxHeight * ratio).toInt()
        return if (w % 2 == 0) w else w + 1
    }

    override fun toString(): String = "${reduced().width}:${reduced().height}"

    companion object {
        val VERTICAL_9_16 = AspectRatio(9, 16)
        val SQUARE_1_1 = AspectRatio(1, 1)
        val WIDE_16_9 = AspectRatio(16, 9)
        val PORTRAIT_4_5 = AspectRatio(4, 5)
        val CINEMA_239 = AspectRatio(239, 100)

        fun parse(text: String): AspectRatio? {
            val parts = text.trim().split(":", "/")
            if (parts.size != 2) return null
            val w = parts[0].trim().toIntOrNull() ?: return null
            val h = parts[1].trim().toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) return null
            return AspectRatio(w, h)
        }

        private fun gcd(
            a: Int,
            b: Int,
        ): Int {
            var x = abs(a)
            var y = abs(b)
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0) 1 else x
        }
    }
}
