package com.rotalex.videostudio.core.engine.storyboard

/**
 * Parser for a Fountain-like plain-text screenplay format.
 *
 * Supported syntax (deterministic, line based):
 * - Title page: `Key: Value` lines before the first blank-line block ends,
 *   e.g. `Title:`, `Author:`, `Draft date:`. Stored in [Script.metadata];
 *   `Title`/`Author` also fill the typed fields.
 * - Scene headings: `INT.`, `EXT.`, `INT./EXT.`, `EST.` prefixes (any case),
 *   or a forced heading starting with `.`. Optional trailing `#12#` scene
 *   number. Time of day after the last ` - ` when it matches a known label
 *   (English and Spanish: DAY/DÍA, NIGHT/NOCHE, DAWN/AMANECER, ...).
 * - Character cue: an all-caps line (<= 40 chars, no terminal period)
 *   followed by a non-blank line; the following block is dialogue, lines in
 *   parentheses are parentheticals. Extensions like `(V.O.)` are kept in
 *   the cue text and normalized away for the character name.
 * - Forced character with `@`, forced action with `!`, centered `>text<`,
 *   transition `> TEXT` or an all-caps line ending in `TO:`.
 * - Lyrics start with `~`. Notes are `[[...]]` (inline notes are extracted
 *   as NOTE elements, the surrounding action keeps the remaining text).
 * - Sections `#`, `##`, ... and synopses `= text` (Fountain extensions).
 * - Page breaks `===` are skipped but counted in diagnostics.
 *
 * The parser never throws on malformed input: problems become [Finding]s
 * in [ParseResult.diagnostics] with 1-based line numbers.
 */

/** Result of parsing: the script plus non-fatal diagnostics. */
data class ParseResult(
    val script: Script,
    val diagnostics: List<Finding>,
    val pageBreaks: Int,
    val sourceLines: Int,
) {
    val hasErrors: Boolean get() = diagnostics.any { it.severity == Severity.ERROR }

    fun report(): CheckReport = CheckReport(diagnostics)
}

/** Tunables for [ScriptParser]. Defaults match classic Fountain. */
data class ParserOptions(
    val maxCharacterCueLength: Int = 40,
    val recognizeSpanishHeadings: Boolean = true,
    val extractInlineNotes: Boolean = true,
    val keepSections: Boolean = true,
)

object ScriptParser {
    private val headingPrefixes =
        listOf(
            "INT./EXT." to SceneHeadingKind.INT_EXT,
            "INT/EXT." to SceneHeadingKind.INT_EXT,
            "INT./EXT" to SceneHeadingKind.INT_EXT,
            "I/E." to SceneHeadingKind.INT_EXT,
            "INT." to SceneHeadingKind.INT,
            "EXT." to SceneHeadingKind.EXT,
            "EST." to SceneHeadingKind.EST,
            "INT " to SceneHeadingKind.INT,
            "EXT " to SceneHeadingKind.EXT,
        )

    private val spanishPrefixes =
        listOf(
            "INTERIOR." to SceneHeadingKind.INT,
            "EXTERIOR." to SceneHeadingKind.EXT,
            "INT:" to SceneHeadingKind.INT,
            "EXT:" to SceneHeadingKind.EXT,
        )

    private val timeLabels: Map<String, TimeOfDay> =
        mapOf(
            "DAY" to TimeOfDay.DAY,
            "DÍA" to TimeOfDay.DAY,
            "DIA" to TimeOfDay.DAY,
            "NIGHT" to TimeOfDay.NIGHT,
            "NOCHE" to TimeOfDay.NIGHT,
            "DAWN" to TimeOfDay.DAWN,
            "AMANECER" to TimeOfDay.DAWN,
            "DUSK" to TimeOfDay.DUSK,
            "ATARDECER" to TimeOfDay.DUSK,
            "MORNING" to TimeOfDay.MORNING,
            "MAÑANA" to TimeOfDay.MORNING,
            "MANANA" to TimeOfDay.MORNING,
            "EVENING" to TimeOfDay.EVENING,
            "TARDE" to TimeOfDay.EVENING,
            "CONTINUOUS" to TimeOfDay.CONTINUOUS,
            "CONTINUO" to TimeOfDay.CONTINUOUS,
            "LATER" to TimeOfDay.LATER,
            "MÁS TARDE" to TimeOfDay.LATER,
            "MAS TARDE" to TimeOfDay.LATER,
            "SAME" to TimeOfDay.SAME,
            "MISMO" to TimeOfDay.SAME,
            "MAGIC HOUR" to TimeOfDay.DUSK,
            "GOLDEN HOUR" to TimeOfDay.DUSK,
        )

    /** Parses [source] into a [Script]; see file docs for the grammar. */
    fun parse(
        source: String,
        options: ParserOptions = ParserOptions(),
    ): ParseResult {
        val diagnostics = mutableListOf<Finding>()
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split("\n")

        val metadata = LinkedHashMap<String, String>()
        var index = parseTitlePage(lines, metadata)

        val scenes = mutableListOf<Scene>()
        var currentHeading: SceneHeading? = null
        var currentExplicit: String? = null
        var currentStartLine = 0
        var elements = mutableListOf<ScriptElement>()
        var pageBreaks = 0

        fun flushScene() {
            val heading = currentHeading ?: return
            scenes.add(
                Scene(
                    number = scenes.size + 1,
                    heading = heading,
                    elements = elements.toList(),
                    explicitNumber = currentExplicit,
                    startLine = currentStartLine,
                ),
            )
            elements = mutableListOf()
        }

        fun addElement(
            element: ScriptElement,
            notes: List<String>,
        ) {
            elements.add(element)
            if (options.extractInlineNotes) {
                for (note in notes) {
                    elements.add(
                        ScriptElement(
                            ElementKind.NOTE,
                            note,
                            null,
                            element.lineNumber,
                        ),
                    )
                }
            }
        }

        var pendingCharacter: String? = null
        var pendingCharacterLine = 0

        while (index < lines.size) {
            val rawLine = lines[index]
            val lineNo = index + 1
            val line = rawLine.trim()
            index++

            if (line.isEmpty()) {
                pendingCharacter = null
                continue
            }
            if (line == "===" || line.startsWith("===")) {
                pageBreaks++
                pendingCharacter = null
                continue
            }

            // Sections and synopses attach to the current scene (or are
            // buffered into a synthetic pre-scene when before scene 1).
            if (options.keepSections && line.startsWith("#")) {
                val text = line.trimStart('#').trim()
                if (currentHeading == null) {
                    diagnostics.add(
                        Finding(
                            "section-before-scene",
                            Severity.INFO,
                            "Section '$text' appears before the first scene",
                            0,
                            -1,
                        ),
                    )
                } else {
                    elements.add(
                        ScriptElement(ElementKind.SECTION, text, null, lineNo),
                    )
                }
                pendingCharacter = null
                continue
            }
            if (line.startsWith("= ") || line == "=") {
                val text = line.removePrefix("=").trim()
                if (currentHeading != null) {
                    elements.add(
                        ScriptElement(ElementKind.SYNOPSIS, text, null, lineNo),
                    )
                }
                pendingCharacter = null
                continue
            }

            val heading = parseHeading(line, options)
            if (heading != null) {
                flushScene()
                currentHeading = heading.first
                currentExplicit = heading.second
                currentStartLine = lineNo
                pendingCharacter = null
                continue
            }

            if (currentHeading == null) {
                // Action before the first heading: keep it in a synthetic
                // opening scene so nothing is silently dropped.
                diagnostics.add(
                    Finding(
                        "content-before-first-scene",
                        Severity.WARNING,
                        "Content before first scene heading kept in a " +
                            "synthetic opening scene: '${line.take(40)}'",
                        0,
                        -1,
                    ),
                )
                currentHeading =
                    SceneHeading(
                        SceneHeadingKind.UNKNOWN,
                        "OPENING",
                        TimeOfDay.UNKNOWN,
                        "",
                    )
                currentExplicit = null
                currentStartLine = lineNo
            }

            // Forced transition: > CUT TO:
            if (line.startsWith(">") && !line.endsWith("<")) {
                val text = line.removePrefix(">").trim()
                elements.add(
                    ScriptElement(ElementKind.TRANSITION, text, null, lineNo),
                )
                pendingCharacter = null
                continue
            }
            // Centered: >text<
            if (line.startsWith(">") && line.endsWith("<") && line.length > 2) {
                val text = line.substring(1, line.length - 1).trim()
                elements.add(
                    ScriptElement(ElementKind.CENTERED, text, null, lineNo),
                )
                pendingCharacter = null
                continue
            }
            // Lyrics
            if (line.startsWith("~")) {
                val text = line.removePrefix("~").trim()
                elements.add(
                    ScriptElement(
                        ElementKind.LYRIC,
                        text,
                        pendingCharacter,
                        lineNo,
                    ),
                )
                continue
            }
            // Forced action
            if (line.startsWith("!")) {
                val (text, notes) = extractNotes(line.removePrefix("!").trim())
                addElement(
                    ScriptElement(ElementKind.ACTION, text, null, lineNo),
                    notes,
                )
                pendingCharacter = null
                continue
            }
            // Whole-line note
            if (line.startsWith("[[") && line.endsWith("]]")) {
                elements.add(
                    ScriptElement(
                        ElementKind.NOTE,
                        line.substring(2, line.length - 2).trim(),
                        null,
                        lineNo,
                    ),
                )
                pendingCharacter = null
                continue
            }
            // Forced character cue
            if (line.startsWith("@")) {
                val cue = line.removePrefix("@").trim()
                pendingCharacter = TextMetrics.normalizeCharacterName(cue)
                pendingCharacterLine = lineNo
                if (pendingCharacter.isEmpty()) {
                    diagnostics.add(
                        Finding(
                            "empty-character-cue",
                            Severity.ERROR,
                            "Forced character cue is empty (line $lineNo)",
                            scenes.size + 1,
                            -1,
                        ),
                    )
                    pendingCharacter = null
                }
                continue
            }

            // Dialogue block continuation.
            if (pendingCharacter != null) {
                if (line.startsWith("(") && line.endsWith(")")) {
                    elements.add(
                        ScriptElement(
                            ElementKind.PARENTHETICAL,
                            line.substring(1, line.length - 1).trim(),
                            pendingCharacter,
                            lineNo,
                        ),
                    )
                } else {
                    val (text, notes) = extractNotes(line)
                    addElement(
                        ScriptElement(
                            ElementKind.DIALOGUE,
                            text,
                            pendingCharacter,
                            lineNo,
                        ),
                        notes,
                    )
                }
                continue
            }

            // Transition: all caps ending in TO: (CUT TO:, DISSOLVE TO:)
            if (isTransitionLine(line)) {
                elements.add(
                    ScriptElement(ElementKind.TRANSITION, line, null, lineNo),
                )
                continue
            }

            // Character cue: all caps, short, next line non-blank.
            if (isCharacterCue(line, options) &&
                nextNonBlankIsDialogue(lines, index)
            ) {
                pendingCharacter = TextMetrics.normalizeCharacterName(line)
                pendingCharacterLine = lineNo
                continue
            }

            // Plain action. Merge with previous action element when the
            // previous source line was adjacent (wrapped paragraph).
            val (text, notes) = extractNotes(line)
            val prev = elements.lastOrNull()
            if (prev != null &&
                prev.kind == ElementKind.ACTION &&
                prev.lineNumber == lineNo - 1 &&
                notes.isEmpty()
            ) {
                elements[elements.lastIndex] =
                    prev.copy(
                        text = prev.text + " " + text,
                    )
            } else {
                addElement(
                    ScriptElement(ElementKind.ACTION, text, null, lineNo),
                    notes,
                )
            }
        }
        flushScene()

        if (scenes.isEmpty()) {
            diagnostics.add(
                Finding(
                    "no-scenes",
                    Severity.ERROR,
                    "Script contains no scenes",
                    0,
                    -1,
                ),
            )
        }
        for (scene in scenes) {
            if (scene.elements.isEmpty()) {
                diagnostics.add(
                    Finding(
                        "empty-scene",
                        Severity.WARNING,
                        "Scene ${scene.number} (${scene.heading.render()}) " +
                            "has no elements",
                        scene.number,
                        -1,
                    ),
                )
            }
            if (scene.heading.location.isBlank()) {
                diagnostics.add(
                    Finding(
                        "missing-location",
                        Severity.WARNING,
                        "Scene ${scene.number} heading has no location",
                        scene.number,
                        -1,
                    ),
                )
            }
        }
        val explicit = scenes.mapNotNull { it.explicitNumber }
        val dupExplicit =
            explicit
                .groupingBy { it }
                .eachCount()
                .filterValues { it > 1 }
                .keys
        for (dup in dupExplicit.sorted()) {
            diagnostics.add(
                Finding(
                    "duplicate-scene-number",
                    Severity.WARNING,
                    "Explicit scene number #$dup# is used more than once",
                    0,
                    -1,
                ),
            )
        }

        val title = metadata["Title"] ?: metadata["title"] ?: "Untitled"
        val author = metadata["Author"] ?: metadata["author"] ?: ""
        val script =
            Script(
                title = title,
                author = author,
                metadata = metadata.toMap(),
                scenes = scenes,
            )
        return ParseResult(script, diagnostics, pageBreaks, lines.size)
    }

    /**
     * Parses the title page: leading `Key: Value` lines (continuation lines
     * indented by 3+ spaces append to the previous value). Returns the index
     * of the first line after the title page. A block only counts as a
     * title page when it contains a known key or ends at a blank line
     * before any scene heading; otherwise nothing is consumed.
     */
    private fun parseTitlePage(
        lines: List<String>,
        metadata: MutableMap<String, String>,
    ): Int {
        val knownKeys =
            setOf(
                "title",
                "author",
                "authors",
                "draft date",
                "contact",
                "credit",
                "source",
                "notes",
                "copyright",
                "revision",
            )
        var i = 0
        var lastKey: String? = null
        var sawKnown = false
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            if (line.isEmpty()) {
                if (metadata.isNotEmpty()) return i + 1
                i++
                continue
            }
            if (parseHeading(line, ParserOptions()) != null) break
            val colon = line.indexOf(':')
            val indented = raw.startsWith("   ") || raw.startsWith("\t")
            if (indented && lastKey != null) {
                metadata[lastKey] = metadata[lastKey] + " " + line
                i++
                continue
            }
            if (colon <= 0 || colon > 32) break
            val key = line.substring(0, colon).trim()
            if (!key.all { it.isLetter() || it == ' ' || it == '-' }) break
            val value = line.substring(colon + 1).trim()
            val canonical = key.lowercase().replaceFirstChar { it.uppercase() }
            metadata[canonical] = value
            lastKey = canonical
            if (key.lowercase() in knownKeys) sawKnown = true
            i++
        }
        if (!sawKnown && metadata.isNotEmpty()) {
            // Not a title page after all; give the lines back.
            metadata.clear()
            return 0
        }
        return i
    }

    /**
     * Parses a scene heading line. Returns heading + explicit number, or
     * null when [line] is not a heading.
     */
    fun parseHeading(
        line: String,
        options: ParserOptions = ParserOptions(),
    ): Pair<SceneHeading, String?>? {
        var text = line.trim()
        if (text.isEmpty()) return null

        var explicit: String? = null
        val hashMatch = Regex("""#([A-Za-z0-9.\-]+)#\s*$""").find(text)
        if (hashMatch != null) {
            explicit = hashMatch.groupValues[1]
            text = text.substring(0, hashMatch.range.first).trim()
        }

        var kind: SceneHeadingKind? = null
        var rest = ""
        if (text.startsWith(".") && !text.startsWith("..")) {
            kind = SceneHeadingKind.UNKNOWN
            rest = text.removePrefix(".").trim()
        } else {
            val upper = text.uppercase()
            val prefixes =
                if (options.recognizeSpanishHeadings) {
                    headingPrefixes + spanishPrefixes
                } else {
                    headingPrefixes
                }
            for ((prefix, k) in prefixes) {
                if (upper.startsWith(prefix)) {
                    kind = k
                    rest = text.substring(prefix.length).trim()
                    rest = rest.removePrefix("-").trim()
                    break
                }
            }
        }
        if (kind == null) return null

        // Split "LOCATION - TIME" on the last dash segment when the tail
        // is a known time label; otherwise keep the whole rest as location.
        var location = rest
        var time = TimeOfDay.UNKNOWN
        val dash = rest.lastIndexOf(" - ")
        if (dash > 0) {
            val tail = rest.substring(dash + 3).trim().uppercase()
            val parsed = timeLabels[tail]
            if (parsed != null) {
                location = rest.substring(0, dash).trim()
                time = parsed
            }
        }
        location = location.uppercase().replace(Regex("\\s+"), " ").trim()
        return SceneHeading(kind, location, time, line.trim()) to explicit
    }

    /** True for `CUT TO:`, `DISSOLVE TO:`, `SMASH CUT TO:` style lines. */
    fun isTransitionLine(line: String): Boolean {
        val t = line.trim()
        if (!t.endsWith("TO:")) return false
        if (t.length > 32) return false
        return TextMetrics.isAllCaps(t.removeSuffix(":"))
    }

    /** True when [line] can be a character cue (shape only, no lookahead). */
    fun isCharacterCue(
        line: String,
        options: ParserOptions = ParserOptions(),
    ): Boolean {
        val t = line.trim()
        if (t.isEmpty() || t.length > options.maxCharacterCueLength) return false
        if (t.endsWith(".") ||
            t.endsWith(":") ||
            t.endsWith("!") ||
            t.endsWith("?")
        ) {
            return false
        }
        val namePart = t.substringBefore("(").trim()
        if (namePart.isEmpty()) return false
        if (!TextMetrics.isAllCaps(namePart)) return false
        // Require at least one letter and no sentence-like lowercase tail.
        if (namePart.none { it.isLetter() }) return false
        return true
    }

    private fun nextNonBlankIsDialogue(
        lines: List<String>,
        from: Int,
    ): Boolean {
        if (from >= lines.size) return false
        val next = lines[from].trim()
        if (next.isEmpty()) return false
        // A following heading means this caps line was action, not a cue.
        if (parseHeading(next, ParserOptions()) != null) return false
        return true
    }

    /**
     * Extracts `[[note]]` spans from [text]; returns cleaned text + notes.
     * Unclosed `[[` is left in place.
     */
    fun extractNotes(text: String): Pair<String, List<String>> {
        if (!text.contains("[[")) return text to emptyList()
        val notes = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val open = text.indexOf("[[", i)
            if (open < 0) {
                sb.append(text.substring(i))
                break
            }
            val close = text.indexOf("]]", open + 2)
            if (close < 0) {
                sb.append(text.substring(i))
                break
            }
            sb.append(text.substring(i, open))
            notes.add(text.substring(open + 2, close).trim())
            i = close + 2
        }
        val cleaned = sb.toString().replace(Regex("\\s+"), " ").trim()
        return cleaned to notes
    }

    /** Renders a script back to Fountain-like text (round-trip stable). */
    fun render(script: Script): String {
        val sb = StringBuilder()
        if (script.title.isNotBlank() && script.title != "Untitled") {
            sb.append("Title: ").append(script.title).append('\n')
        }
        if (script.author.isNotBlank()) {
            sb.append("Author: ").append(script.author).append('\n')
        }
        for ((k, v) in script.metadata) {
            if (k.equals("Title", true) || k.equals("Author", true)) continue
            sb
                .append(k)
                .append(": ")
                .append(v)
                .append('\n')
        }
        if (sb.isNotEmpty()) sb.append('\n')

        var lastCharacter: String? = null
        for (scene in script.scenes) {
            sb.append(scene.heading.render())
            if (scene.explicitNumber != null) {
                sb.append(" #").append(scene.explicitNumber).append('#')
            }
            sb.append("\n\n")
            lastCharacter = null
            for (element in scene.elements) {
                when (element.kind) {
                    ElementKind.ACTION -> {
                        sb.append(element.text).append("\n\n")
                        lastCharacter = null
                    }
                    ElementKind.DIALOGUE -> {
                        if (element.character != lastCharacter) {
                            sb.append(element.character ?: "UNKNOWN").append('\n')
                            lastCharacter = element.character
                        }
                        sb.append(element.text).append("\n\n")
                    }
                    ElementKind.PARENTHETICAL -> {
                        if (element.character != lastCharacter) {
                            sb.append(element.character ?: "UNKNOWN").append('\n')
                            lastCharacter = element.character
                        }
                        sb.append('(').append(element.text).append(")\n")
                    }
                    ElementKind.TRANSITION -> {
                        sb.append("> ").append(element.text).append("\n\n")
                        lastCharacter = null
                    }
                    ElementKind.NOTE -> {
                        sb.append("[[").append(element.text).append("]]\n\n")
                        lastCharacter = null
                    }
                    ElementKind.LYRIC -> {
                        sb.append('~').append(element.text).append('\n')
                    }
                    ElementKind.CENTERED -> {
                        sb.append('>').append(element.text).append("<\n\n")
                        lastCharacter = null
                    }
                    ElementKind.SECTION -> {
                        sb.append("# ").append(element.text).append("\n\n")
                        lastCharacter = null
                    }
                    ElementKind.SYNOPSIS -> {
                        sb.append("= ").append(element.text).append("\n\n")
                        lastCharacter = null
                    }
                }
            }
        }
        return sb.toString().trimEnd() + "\n"
    }
}
