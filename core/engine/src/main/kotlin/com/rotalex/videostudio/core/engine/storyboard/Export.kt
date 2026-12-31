package com.rotalex.videostudio.core.engine.storyboard

/**
 * Export formats as pure functions: JSON (with a matching reader for
 * round-trip), CSV (RFC 4180 quoting) and Markdown tables/documents.
 *
 * No external JSON library is used in the compiled code (contract: pure
 * Kotlin JVM, standalone package). The writer is deterministic: fixed key
 * order, 2-space indent, numbers rounded at the boundary. The reader is a
 * small strict JSON parser used to verify round-trips and to import shot
 * lists produced by other tools. See docs/numero-103.md for the library
 * evaluation (kotlinx.serialization) and why it stays behind an adapter.
 */

/** Minimal JSON value model for the reader/writer. */
sealed interface JsonValue {
    data class Obj(
        val entries: List<Pair<String, JsonValue>>,
    ) : JsonValue {
        fun get(key: String): JsonValue? = entries.firstOrNull { it.first == key }?.second

        fun string(key: String): String? = (get(key) as? Str)?.value

        fun number(key: String): Double? = (get(key) as? Num)?.value

        fun array(key: String): List<JsonValue> = (get(key) as? Arr)?.items ?: emptyList()
    }

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue

    data class Str(
        val value: String,
    ) : JsonValue

    data class Num(
        val value: Double,
    ) : JsonValue

    data class Bool(
        val value: Boolean,
    ) : JsonValue

    data object Null : JsonValue
}

object JsonWriter {
    /** Serializes [value] with 2-space indent and stable key order. */
    fun write(value: JsonValue): String {
        val sb = StringBuilder()
        writeValue(value, 0, sb)
        sb.append('\n')
        return sb.toString()
    }

    private fun writeValue(
        value: JsonValue,
        indent: Int,
        sb: StringBuilder,
    ) {
        when (value) {
            is JsonValue.Obj -> {
                if (value.entries.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append("{\n")
                for ((i, entry) in value.entries.withIndex()) {
                    sb.append("  ".repeat(indent + 1))
                    sb.append(quote(entry.first)).append(": ")
                    writeValue(entry.second, indent + 1, sb)
                    if (i < value.entries.lastIndex) sb.append(',')
                    sb.append('\n')
                }
                sb.append("  ".repeat(indent)).append('}')
            }
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                // Short primitive arrays stay on one line.
                val primitives =
                    value.items.all {
                        it is JsonValue.Str ||
                            it is JsonValue.Num ||
                            it is JsonValue.Bool ||
                            it is JsonValue.Null
                    }
                if (primitives && value.items.size <= 8) {
                    sb.append('[')
                    for ((i, item) in value.items.withIndex()) {
                        if (i > 0) sb.append(", ")
                        writeValue(item, indent, sb)
                    }
                    sb.append(']')
                    return
                }
                sb.append("[\n")
                for ((i, item) in value.items.withIndex()) {
                    sb.append("  ".repeat(indent + 1))
                    writeValue(item, indent + 1, sb)
                    if (i < value.items.lastIndex) sb.append(',')
                    sb.append('\n')
                }
                sb.append("  ".repeat(indent)).append(']')
            }
            is JsonValue.Str -> sb.append(quote(value.value))
            is JsonValue.Num -> sb.append(formatNumber(value.value))
            is JsonValue.Bool -> sb.append(value.value.toString())
            JsonValue.Null -> sb.append("null")
        }
    }

    /** JSON string quoting with control-character escapes. */
    fun quote(text: String): String {
        val sb = StringBuilder()
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '' -> sb.append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        sb
                            .append("\\u")
                            .append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** Integers without a decimal point; others trimmed to 3 decimals. */
    fun formatNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        val rounded = StoryboardMath.roundTo(value, 3)
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            rounded.toString()
        }
    }
}

/** Strict JSON parser; throws [IllegalArgumentException] with position. */
object JsonReader {
    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        parser.skipWhitespace()
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.atEnd()) {
            throw IllegalArgumentException(
                "Trailing content at position ${parser.pos}",
            )
        }
        return value
    }

    private class Parser(
        private val text: String,
    ) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        private fun fail(message: String): Nothing = throw IllegalArgumentException("$message at position $pos")

        fun parseValue(): JsonValue {
            if (atEnd()) fail("Unexpected end of input")
            return when (val ch = text[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> parseLiteral("true", JsonValue.Bool(true))
                'f' -> parseLiteral("false", JsonValue.Bool(false))
                'n' -> parseLiteral("null", JsonValue.Null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail("Unexpected character '$ch'")
            }
        }

        private fun parseLiteral(
            word: String,
            value: JsonValue,
        ): JsonValue {
            if (!text.startsWith(word, pos)) fail("Invalid literal")
            pos += word.length
            return value
        }

        private fun parseObject(): JsonValue.Obj {
            pos++ // {
            val entries = mutableListOf<Pair<String, JsonValue>>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return JsonValue.Obj(entries)
            }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[pos] != '"') fail("Expected object key")
                val key = parseString()
                skipWhitespace()
                if (atEnd() || text[pos] != ':') fail("Expected ':'")
                pos++
                skipWhitespace()
                entries.add(key to parseValue())
                skipWhitespace()
                if (atEnd()) fail("Unterminated object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(entries)
                    }
                    else -> fail("Expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): JsonValue.Arr {
            pos++ // [
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWhitespace()
                items.add(parseValue())
                skipWhitespace()
                if (atEnd()) fail("Unterminated array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("Expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            // Assumes text[pos] == '"'
            pos++
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("Unterminated string")
                val ch = text[pos]
                pos++
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) fail("Unterminated escape")
                        when (val esc = text[pos]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 >= text.length) {
                                    fail("Bad unicode escape")
                                }
                                val hex = text.substring(pos + 1, pos + 5)
                                val code =
                                    hex.toIntOrNull(16)
                                        ?: fail("Bad unicode escape")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> fail("Invalid escape '\\$esc'")
                        }
                        pos++
                    }
                    else -> sb.append(ch)
                }
            }
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && text[pos].isDigit()) pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            val value = raw.toDoubleOrNull() ?: fail("Invalid number '$raw'")
            return JsonValue.Num(value)
        }
    }
}

/** RFC 4180 CSV writing and a matching reader. */
object Csv {
    fun escape(field: String): String {
        val needsQuotes =
            field.any {
                it == ',' || it == '"' || it == '\n' || it == '\r'
            }
        if (!needsQuotes) return field
        return "\"" + field.replace("\"", "\"\"") + "\""
    }

    fun row(fields: List<String>): String = fields.joinToString(",") { escape(it) }

    fun write(
        header: List<String>,
        rows: List<List<String>>,
    ): String {
        val sb = StringBuilder()
        sb.append(row(header)).append("\r\n")
        for (r in rows) sb.append(row(r)).append("\r\n")
        return sb.toString()
    }

    /** Parses CSV text into rows of fields (handles quoted newlines). */
    fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var field = StringBuilder()
        var row = mutableListOf<String>()
        var inQuotes = false
        var i = 0

        fun endField() {
            row.add(field.toString())
            field = StringBuilder()
        }

        fun endRow() {
            endField()
            rows.add(row)
            row = mutableListOf()
        }
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    }
                    inQuotes = false
                    i++
                    continue
                }
                field.append(ch)
                i++
                continue
            }
            when (ch) {
                '"' -> {
                    if (field.isEmpty()) {
                        inQuotes = true
                    } else {
                        field.append(ch)
                    }
                    i++
                }
                ',' -> {
                    endField()
                    i++
                }
                '\r' -> {
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                    endRow()
                    i++
                }
                '\n' -> {
                    endRow()
                    i++
                }
                else -> {
                    field.append(ch)
                    i++
                }
            }
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}

/** Markdown table/document helpers. */
object Markdown {
    fun escapeCell(text: String): String =
        text
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", "<br>")

    fun table(
        header: List<String>,
        rows: List<List<String>>,
    ): String {
        val sb = StringBuilder()
        sb
            .append("| ")
            .append(header.joinToString(" | ") { escapeCell(it) })
            .append(" |\n")
        sb
            .append("| ")
            .append(header.joinToString(" | ") { "---" })
            .append(" |\n")
        for (row in rows) {
            val padded =
                (row + List(maxOf(0, header.size - row.size)) { "" })
                    .take(header.size)
            sb
                .append("| ")
                .append(padded.joinToString(" | ") { escapeCell(it) })
                .append(" |\n")
        }
        return sb.toString()
    }

    fun heading(
        level: Int,
        text: String,
    ): String = "#".repeat(level.coerceIn(1, 6)) + " " + text + "\n\n"
}

/**
 * Storyboard exporters. Every function is pure and deterministic; numbers
 * are rounded at the boundary so diffs stay stable across runs.
 */
object StoryboardExport {
    private fun num(v: Double): JsonValue = JsonValue.Num(v)

    private fun str(v: String): JsonValue = JsonValue.Str(v)

    private fun strArr(values: List<String>): JsonValue = JsonValue.Arr(values.map { JsonValue.Str(it) })

    /** Full script as JSON. */
    fun scriptJson(script: Script): String {
        val scenes =
            script.scenes.map { scene ->
                JsonValue.Obj(
                    listOf(
                        "number" to num(scene.number.toDouble()),
                        "id" to str(scene.id),
                        "displayNumber" to str(scene.displayNumber),
                        "heading" to
                            JsonValue.Obj(
                                listOf(
                                    "kind" to str(scene.heading.kind.name),
                                    "location" to str(scene.heading.location),
                                    "timeOfDay" to str(scene.heading.timeOfDay.name),
                                    "rendered" to str(scene.heading.render()),
                                ),
                            ),
                        "elements" to
                            JsonValue.Arr(
                                scene.elements.map { element ->
                                    val entries =
                                        mutableListOf(
                                            "kind" to str(element.kind.name),
                                            "text" to str(element.text),
                                        )
                                    if (element.character != null) {
                                        entries.add("character" to str(element.character))
                                    }
                                    entries.add(
                                        "line" to num(element.lineNumber.toDouble()),
                                    )
                                    JsonValue.Obj(entries)
                                },
                            ),
                        "dialogueWords" to num(scene.dialogueWordCount.toDouble()),
                        "characters" to strArr(scene.speakingCharacters),
                    ),
                )
            }
        val root =
            JsonValue.Obj(
                listOf(
                    "title" to str(script.title),
                    "author" to str(script.author),
                    "metadata" to
                        JsonValue.Obj(
                            script.metadata.entries
                                .sortedBy { it.key }
                                .map { it.key to str(it.value) },
                        ),
                    "sceneCount" to num(script.sceneCount.toDouble()),
                    "characters" to strArr(script.characters),
                    "locations" to strArr(script.locations),
                    "scenes" to JsonValue.Arr(scenes),
                ),
            )
        return JsonWriter.write(root)
    }

    /** Breakdown (beats) as JSON. */
    fun breakdownJson(breakdown: ScriptBreakdown): String {
        val scenes =
            breakdown.scenes.map { scene ->
                JsonValue.Obj(
                    listOf(
                        "scene" to num(scene.sceneNumber.toDouble()),
                        "estimatedSeconds" to num(scene.estimatedSeconds),
                        "dialogueRatio" to num(scene.dialogueRatio),
                        "beats" to
                            JsonValue.Arr(
                                scene.beats.map { beat ->
                                    JsonValue.Obj(
                                        listOf(
                                            "id" to str(beat.id),
                                            "kind" to str(beat.kind.label),
                                            "summary" to str(beat.summary),
                                            "intensity" to num(beat.intensity.toDouble()),
                                            "estimatedSeconds" to
                                                num(beat.estimatedSeconds),
                                            "characters" to strArr(beat.characters),
                                            "elements" to
                                                JsonValue.Arr(
                                                    listOf(
                                                        num(beat.elementRange.first.toDouble()),
                                                        num(beat.elementRange.last.toDouble()),
                                                    ),
                                                ),
                                        ),
                                    )
                                },
                            ),
                    ),
                )
            }
        val root =
            JsonValue.Obj(
                listOf(
                    "totalBeats" to num(breakdown.totalBeats.toDouble()),
                    "totalSeconds" to num(breakdown.totalSeconds),
                    "actBoundaries" to
                        JsonValue.Obj(
                            listOf(
                                "act1End" to
                                    num(breakdown.actBoundaries.act1EndScene.toDouble()),
                                "act2End" to
                                    num(breakdown.actBoundaries.act2EndScene.toDouble()),
                                "act3End" to
                                    num(breakdown.actBoundaries.act3EndScene.toDouble()),
                            ),
                        ),
                    "scenes" to JsonValue.Arr(scenes),
                ),
            )
        return JsonWriter.write(root)
    }

    /** Shot list as JSON (importable by [importShotListJson]). */
    fun shotListJson(shotList: ShotList): String {
        val starts = shotList.startTimes()
        val root =
            JsonValue.Obj(
                listOf(
                    "totalSeconds" to num(shotList.totalSeconds),
                    "averageShotLength" to num(shotList.averageShotLength),
                    "shots" to
                        JsonValue.Arr(
                            shotList.shots.map { shot ->
                                JsonValue.Obj(
                                    listOf(
                                        "id" to str(shot.id),
                                        "scene" to num(shot.sceneNumber.toDouble()),
                                        "index" to num(shot.indexInScene.toDouble()),
                                        "beat" to (
                                            shot.beatId?.let { str(it) }
                                                ?: JsonValue.Null
                                        ),
                                        "size" to str(shot.size.label),
                                        "angle" to str(shot.angle.label),
                                        "movement" to str(shot.movement.label),
                                        "lensMm" to num(shot.lensMm.toDouble()),
                                        "durationSeconds" to num(shot.durationSeconds),
                                        "startSeconds" to num(starts[shot.id] ?: 0.0),
                                        "subject" to str(shot.subject),
                                        "description" to str(shot.description),
                                        "dialogue" to str(shot.dialogueText),
                                        "characters" to strArr(shot.characters),
                                        "direction" to str(shot.direction.name),
                                        "location" to str(shot.locationKey),
                                    ),
                                )
                            },
                        ),
                ),
            )
        return JsonWriter.write(root)
    }

    /** Reads back a shot list written by [shotListJson]. */
    fun importShotListJson(text: String): ShotList {
        val root =
            JsonReader.parse(text) as? JsonValue.Obj
                ?: throw IllegalArgumentException("Shot list JSON must be an object")
        val shots =
            root.array("shots").map { item ->
                val obj =
                    item as? JsonValue.Obj
                        ?: throw IllegalArgumentException("Shot entry must be an object")
                Shot(
                    id = obj.string("id") ?: "sc001-s01",
                    sceneNumber = (obj.number("scene") ?: 1.0).toInt(),
                    indexInScene = (obj.number("index") ?: 1.0).toInt(),
                    beatId = obj.string("beat"),
                    size =
                        ShotSize.fromLabel(obj.string("size") ?: "MS")
                            ?: ShotSize.MEDIUM,
                    angle =
                        CameraAngle.entries.firstOrNull {
                            it.label == obj.string("angle")
                        } ?: CameraAngle.EYE_LEVEL,
                    movement =
                        CameraMovement.entries.firstOrNull {
                            it.label == obj.string("movement")
                        } ?: CameraMovement.STATIC,
                    lensMm = (obj.number("lensMm") ?: 35.0).toInt(),
                    durationSeconds = obj.number("durationSeconds") ?: 3.0,
                    subject = obj.string("subject") ?: "",
                    description = obj.string("description") ?: "",
                    dialogueText = obj.string("dialogue") ?: "",
                    characters =
                        obj
                            .array("characters")
                            .mapNotNull { (it as? JsonValue.Str)?.value },
                    direction =
                        ScreenDirection.entries.firstOrNull {
                            it.name == obj.string("direction")
                        } ?: ScreenDirection.UNKNOWN,
                    locationKey = obj.string("location") ?: "",
                )
            }
        return ShotList(
            shots,
            StoryboardMath.seconds3(shots.sumOf { it.durationSeconds }),
        )
    }

    /** Panels + layout as JSON (geometry included, drawing summarized). */
    fun panelsJson(layout: StoryboardLayout): String {
        val pages =
            layout.pages.mapIndexed { pageIndex, page ->
                JsonValue.Obj(
                    listOf(
                        "page" to num((pageIndex + 1).toDouble()),
                        "panels" to
                            JsonValue.Arr(
                                page.map { placed ->
                                    JsonValue.Obj(
                                        listOf(
                                            "id" to str(placed.panel.id),
                                            "shot" to str(placed.panel.shotId),
                                            "scene" to
                                                num(placed.panel.sceneNumber.toDouble()),
                                            "caption" to str(placed.panel.caption),
                                            "dialogue" to
                                                str(placed.panel.dialogueExcerpt),
                                            "durationSeconds" to
                                                num(placed.panel.durationSeconds),
                                            "x" to num(placed.x),
                                            "y" to num(placed.y),
                                            "width" to num(placed.frameWidth),
                                            "height" to num(placed.frameHeight),
                                            "primitives" to
                                                num(
                                                    placed.panel.drawing.size
                                                        .toDouble(),
                                                ),
                                        ),
                                    )
                                },
                            ),
                    ),
                )
            }
        val root =
            JsonValue.Obj(
                listOf(
                    "aspect" to str(layout.aspect.toString()),
                    "pageCount" to num(layout.pageCount.toDouble()),
                    "panelCount" to num(layout.panelCount.toDouble()),
                    "pages" to JsonValue.Arr(pages),
                ),
            )
        return JsonWriter.write(root)
    }

    /** Findings report as JSON. */
    fun reportJson(report: CheckReport): String {
        val root =
            JsonValue.Obj(
                listOf(
                    "errors" to num(report.errors.size.toDouble()),
                    "warnings" to num(report.warnings.size.toDouble()),
                    "infos" to num(report.infos.size.toDouble()),
                    "findings" to
                        JsonValue.Arr(
                            report.findings.map { finding ->
                                JsonValue.Obj(
                                    listOf(
                                        "code" to str(finding.code),
                                        "severity" to str(finding.severity.name),
                                        "message" to str(finding.message),
                                        "scene" to num(finding.sceneNumber.toDouble()),
                                    ),
                                )
                            },
                        ),
                ),
            )
        return JsonWriter.write(root)
    }

    /** Shot list as CSV with start timecodes. */
    fun shotListCsv(shotList: ShotList): String {
        val starts = shotList.startTimes()
        val rows =
            shotList.shots.map { shot ->
                listOf(
                    shot.id,
                    shot.sceneNumber.toString(),
                    shot.beatId ?: "",
                    shot.size.label,
                    shot.angle.label,
                    shot.movement.label,
                    shot.lensMm.toString(),
                    StoryboardMath.formatTimecode(starts[shot.id] ?: 0.0),
                    JsonWriter.formatNumber(shot.durationSeconds),
                    shot.subject,
                    shot.description,
                    shot.dialogueText,
                    shot.locationKey,
                )
            }
        return Csv.write(
            listOf(
                "shot",
                "scene",
                "beat",
                "size",
                "angle",
                "movement",
                "lens_mm",
                "start",
                "duration_s",
                "subject",
                "description",
                "dialogue",
                "location",
            ),
            rows,
        )
    }

    /** Scene breakdown summary as CSV. */
    fun breakdownCsv(
        script: Script,
        breakdown: ScriptBreakdown,
        timing: ScriptTiming,
    ): String {
        val timingByScene = timing.scenes.associateBy { it.sceneNumber }
        val rows =
            script.scenes.map { scene ->
                val sceneBreakdown =
                    breakdown.scenes
                        .firstOrNull { it.sceneNumber == scene.number }
                val sceneTiming = timingByScene[scene.number]
                listOf(
                    scene.number.toString(),
                    scene.heading.render(),
                    scene.heading.location,
                    scene.heading.timeOfDay.label,
                    (sceneBreakdown?.beats?.size ?: 0).toString(),
                    scene.speakingCharacters.joinToString("; "),
                    scene.dialogueWordCount.toString(),
                    JsonWriter.formatNumber(sceneTiming?.totalSeconds ?: 0.0),
                    StoryboardMath.formatTimecode(sceneTiming?.totalSeconds ?: 0.0),
                )
            }
        return Csv.write(
            listOf(
                "scene",
                "heading",
                "location",
                "time_of_day",
                "beats",
                "characters",
                "dialogue_words",
                "duration_s",
                "duration",
            ),
            rows,
        )
    }

    /** Timing report as CSV, one row per scene with cumulative start. */
    fun timingCsv(timing: ScriptTiming): String {
        val starts = NarrationTiming.sceneStartTimes(timing)
        val rows =
            timing.scenes.map { scene ->
                listOf(
                    scene.sceneNumber.toString(),
                    StoryboardMath.formatTimecode(starts[scene.sceneNumber] ?: 0.0),
                    JsonWriter.formatNumber(scene.dialogueSeconds),
                    JsonWriter.formatNumber(scene.actionSeconds),
                    JsonWriter.formatNumber(scene.totalSeconds),
                    scene.dialogueWords.toString(),
                )
            }
        return Csv.write(
            listOf(
                "scene",
                "start",
                "dialogue_s",
                "action_s",
                "total_s",
                "dialogue_words",
            ),
            rows,
        )
    }

    /** Full storyboard document in Markdown. */
    fun storyboardMarkdown(
        script: Script,
        breakdown: ScriptBreakdown,
        shotList: ShotList,
        timing: ScriptTiming,
    ): String {
        val sb = StringBuilder()
        sb.append(Markdown.heading(1, "Storyboard — ${script.title}"))
        if (script.author.isNotBlank()) {
            sb.append("Autor: ").append(script.author).append("\n\n")
        }
        sb.append("- Escenas: ").append(script.sceneCount).append('\n')
        sb.append("- Beats: ").append(breakdown.totalBeats).append('\n')
        sb.append("- Planos: ").append(shotList.shots.size).append('\n')
        sb
            .append("- Duración estimada: ")
            .append(StoryboardMath.formatTimecode(timing.totalSeconds))
            .append(" (")
            .append(JsonWriter.formatNumber(timing.totalSeconds))
            .append(" s)\n")
        sb
            .append("- Plano medio: ")
            .append(JsonWriter.formatNumber(shotList.averageShotLength))
            .append(" s\n\n")

        sb.append(Markdown.heading(2, "Escenas"))
        val timingByScene = timing.scenes.associateBy { it.sceneNumber }
        sb.append(
            Markdown.table(
                listOf("Escena", "Encabezado", "Beats", "Duración", "Personajes"),
                script.scenes.map { scene ->
                    val beats =
                        breakdown.scenes
                            .firstOrNull { it.sceneNumber == scene.number }
                            ?.beats
                            ?.size ?: 0
                    listOf(
                        scene.number.toString(),
                        scene.heading.render(),
                        beats.toString(),
                        StoryboardMath.formatTimecode(
                            timingByScene[scene.number]?.totalSeconds ?: 0.0,
                        ),
                        scene.speakingCharacters.joinToString(", "),
                    )
                },
            ),
        )
        sb.append('\n')

        for (scene in script.scenes) {
            sb.append(
                Markdown.heading(
                    2,
                    "Escena ${scene.number} — ${scene.heading.render()}",
                ),
            )
            val sceneBreakdown =
                breakdown.scenes
                    .firstOrNull { it.sceneNumber == scene.number }
            if (sceneBreakdown != null) {
                sb.append(Markdown.heading(3, "Beats"))
                sb.append(
                    Markdown.table(
                        listOf("Beat", "Tipo", "Intensidad", "Resumen"),
                        sceneBreakdown.beats.map { beat ->
                            listOf(
                                beat.id,
                                beat.kind.label,
                                beat.intensity.toString(),
                                beat.summary,
                            )
                        },
                    ),
                )
                sb.append('\n')
            }
            val shots = shotList.shotsInScene(scene.number)
            if (shots.isNotEmpty()) {
                sb.append(Markdown.heading(3, "Planos"))
                sb.append(
                    Markdown.table(
                        listOf(
                            "Plano",
                            "Tamaño",
                            "Lente",
                            "Movimiento",
                            "Duración",
                            "Sujeto",
                            "Diálogo",
                        ),
                        shots.map { shot ->
                            listOf(
                                shot.id,
                                shot.size.label,
                                shot.lensMm.toString() + "mm",
                                shot.movement.label,
                                StoryboardMath.formatTimecode(
                                    shot.durationSeconds,
                                ),
                                shot.subject,
                                StoryboardPanels.excerpt(
                                    shot.dialogueText,
                                    60,
                                ),
                            )
                        },
                    ),
                )
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    /** Findings as a Markdown checklist grouped by severity. */
    fun reportMarkdown(
        title: String,
        report: CheckReport,
    ): String {
        val sb = StringBuilder()
        sb.append(Markdown.heading(1, title))
        sb.append("- Errores: ").append(report.errors.size).append('\n')
        sb.append("- Avisos: ").append(report.warnings.size).append('\n')
        sb.append("- Notas: ").append(report.infos.size).append("\n\n")
        if (report.findings.isEmpty()) {
            sb.append("Sin hallazgos.\n")
            return sb.toString()
        }
        sb.append(
            Markdown.table(
                listOf("Severidad", "Código", "Escena", "Mensaje"),
                report.sorted().findings.map { finding ->
                    listOf(
                        finding.severity.name,
                        finding.code,
                        if (finding.sceneNumber > 0) {
                            finding.sceneNumber.toString()
                        } else {
                            "—"
                        },
                        finding.message,
                    )
                },
            ),
        )
        return sb.toString()
    }
}
