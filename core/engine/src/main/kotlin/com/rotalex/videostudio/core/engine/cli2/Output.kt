package com.rotalex.videostudio.core.engine.cli2

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Output rendering: one [Envelope] per command, rendered as human tables,
 * JSON, NDJSON, CSV/TSV or YAML. Scripts get a stable envelope; humans get
 * aligned tables, trees, progress bars and sparklines. Color is semantic
 * and fully suppressible (NO_COLOR / --color=never / non-TTY).
 */
data class Envelope(
    val ok: Boolean,
    val command: String,
    val data: JsonValue = JsonValue.Null,
    val warnings: List<String> = emptyList(),
    val error: CliError? = null,
    val meta: Map<String, JsonValue> = emptyMap(),
) {
    fun toJson(): JsonValue {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["ok"] = JsonValue.Bool(ok)
        fields["command"] = JsonValue.Str(command)
        if (error != null) fields["error"] = error.toJson() else fields["data"] = data
        if (warnings.isNotEmpty()) fields["warnings"] = jsonArr(warnings)
        if (meta.isNotEmpty()) fields["meta"] = JsonValue.Obj(LinkedHashMap(meta))
        return JsonValue.Obj(fields)
    }

    companion object {
        fun success(
            command: String,
            data: JsonValue,
            warnings: List<String> = emptyList(),
            meta: Map<String, JsonValue> = emptyMap(),
        ) = Envelope(true, command, data, warnings, null, meta)

        fun failure(
            command: String,
            error: CliError,
            warnings: List<String> = emptyList(),
        ) = Envelope(false, command, JsonValue.Null, warnings, error)
    }
}

enum class Align { LEFT, RIGHT, CENTER }

enum class TableStyle { UNICODE, ASCII, PLAIN, MARKDOWN }

data class TableColumn(
    val header: String,
    val align: Align = Align.LEFT,
    val maxWidth: Int = 48,
    val minWidth: Int = 3,
)

class Table(
    val columns: List<TableColumn>,
    val rows: List<List<String>>,
) {
    fun render(
        style: TableStyle = TableStyle.UNICODE,
        color: Boolean = false,
        maxTotalWidth: Int = 0,
    ): String {
        if (columns.isEmpty()) return ""
        val widths =
            columns
                .mapIndexed { idx, col ->
                    val content =
                        max(
                            TextUtil.displayWidth(col.header),
                            rows.maxOfOrNull { TextUtil.displayWidth(it.getOrElse(idx) { "" }) } ?: 0,
                        )
                    content.coerceIn(col.minWidth, col.maxWidth)
                }.toMutableList()
        if (maxTotalWidth > 0) shrinkToFit(widths, maxTotalWidth, style)
        val sb = StringBuilder()

        fun border(
            left: String,
            mid: String,
            right: String,
            fill: String,
        ) {
            sb.append(left)
            widths.forEachIndexed { idx, w ->
                if (idx > 0) sb.append(mid)
                sb.append(fill.repeat(w + 2))
            }
            sb.append(right).append('\n')
        }

        fun row(
            cells: List<String>,
            header: Boolean,
        ) {
            val sep =
                when (style) {
                    TableStyle.UNICODE -> "│"
                    TableStyle.ASCII -> "|"
                    TableStyle.PLAIN -> "  "
                    TableStyle.MARKDOWN -> "|"
                }
            if (style == TableStyle.PLAIN) {
                cells.forEachIndexed { idx, cell ->
                    if (idx > 0) sb.append(sep)
                    sb.append(alignCell(cell, widths[idx], columns[idx].align))
                }
                sb.append('\n')
                return
            }
            sb.append(sep)
            cells.forEachIndexed { idx, cell ->
                val aligned =
                    if (style == TableStyle.MARKDOWN) {
                        cell
                    } else {
                        alignCell(
                            TextUtil.truncate(cell, widths[idx]),
                            widths[idx],
                            if (header) Align.LEFT else columns[idx].align,
                        )
                    }
                sb
                    .append(' ')
                    .append(if (header && color) Ansi.bold(aligned) else aligned)
                    .append(' ')
                    .append(sep)
            }
            sb.append('\n')
        }
        when (style) {
            TableStyle.UNICODE -> {
                border("┌", "┬", "┐", "─")
                row(columns.map { it.header }, true)
                border("├", "┼", "┤", "─")
                rows.forEach { row(it, false) }
                border("└", "┴", "┘", "─")
            }
            TableStyle.ASCII -> {
                border("+", "+", "+", "-")
                row(columns.map { it.header }, true)
                border("+", "+", "+", "-")
                rows.forEach { row(it, false) }
                border("+", "+", "+", "-")
            }
            TableStyle.MARKDOWN -> {
                row(columns.map { it.header }, true)
                sb.append('|')
                columns.forEach { col ->
                    sb.append(
                        when (col.align) {
                            Align.LEFT -> "---|"
                            Align.RIGHT -> "---:|"
                            Align.CENTER -> ":---:|"
                        },
                    )
                }
                sb.append('\n')
                rows.forEach { row(it, false) }
            }
            TableStyle.PLAIN -> {
                row(columns.map { it.header.uppercase() }, true)
                rows.forEach { row(it, false) }
            }
        }
        return sb.toString().trimEnd('\n')
    }

    private fun shrinkToFit(
        widths: MutableList<Int>,
        maxTotal: Int,
        style: TableStyle,
    ) {
        fun total() = widths.sum() + widths.size * 3 + 1
        var guard = 0
        while (total() > maxTotal && guard++ < 10000) {
            val widest = widths.indices.maxByOrNull { widths[it] } ?: return
            if (widths[widest] <= columns[widest].minWidth) return
            widths[widest]--
        }
    }

    private fun alignCell(
        cell: String,
        width: Int,
        align: Align,
    ): String =
        when (align) {
            Align.LEFT -> TextUtil.padEndVisible(cell, width)
            Align.RIGHT -> TextUtil.padStartVisible(cell, width)
            Align.CENTER -> TextUtil.centerVisible(cell, width)
        }

    companion object {
        /** Build from JSON rows; columns from [fields] or first row's keys. */
        fun fromJson(
            rows: List<JsonValue>,
            fields: List<String>? = null,
            maxWidth: Int = 0,
        ): Table {
            val objs = rows.filterIsInstance<JsonValue.Obj>()
            val allKeys =
                fields ?: objs
                    .firstOrNull()
                    ?.fields
                    ?.keys
                    ?.toList()
                    ?: emptyList()
            val keys =
                if (fields != null || maxWidth <= 0) {
                    allKeys
                } else {
                    selectKeys(objs, allKeys, maxWidth)
                }
            val columns =
                keys.map { key ->
                    val numeric =
                        objs.all {
                            val v = it.fields[key]
                            v == null || v is JsonValue.Num
                        }
                    TableColumn(key, if (numeric) Align.RIGHT else Align.LEFT)
                }
            val cells = objs.map { obj -> keys.map { obj.fields[it]?.display() ?: "" } }
            return Table(columns, cells)
        }

        /** Pick the columns that fit [maxWidth], identity/status first. */
        private fun selectKeys(
            objs: List<JsonValue.Obj>,
            allKeys: List<String>,
            maxWidth: Int,
        ): List<String> {
            val priority =
                listOf(
                    "slug",
                    "id",
                    "name",
                    "title",
                    "status",
                    "platform",
                    "date",
                    "preset",
                    "priority",
                    "views",
                )
            val ordered =
                priority.filter { it in allKeys } +
                    allKeys.filter { it !in priority }
            val chosen = mutableListOf<String>()
            var used = 1
            for (key in ordered) {
                val w =
                    maxOf(
                        TextUtil.displayWidth(key),
                        objs.maxOfOrNull {
                            TextUtil.displayWidth(it.fields[key]?.display() ?: "")
                        } ?: 0,
                    ).coerceIn(3, 24)
                if (chosen.isNotEmpty() && used + w + 3 > maxWidth) continue
                chosen.add(key)
                used += w + 3
            }
            return allKeys.filter { it in chosen }
        }
    }
}

object OutputRenderer {
    data class Options(
        val format: OutputFormat = OutputFormat.HUMAN,
        val color: Boolean = false,
        val width: Int = 80,
        val tableStyle: TableStyle = TableStyle.UNICODE,
        val fields: List<String>? = null,
    )

    fun render(
        envelope: Envelope,
        options: Options,
    ): String =
        when (options.format) {
            OutputFormat.JSON -> Json.write(envelope.toJson(), pretty = true)
            OutputFormat.NDJSON -> ndjson(envelope)
            OutputFormat.CSV -> delimited(envelope, ',')
            OutputFormat.TSV -> delimited(envelope, '\t')
            OutputFormat.YAML -> yaml(envelope.toJson())
            OutputFormat.HUMAN -> human(envelope, options)
        }

    private fun ndjson(envelope: Envelope): String {
        val data = envelope.data
        val items = (data as? JsonValue.Obj)?.arr("items")
        return if (envelope.ok && items != null && items.isNotEmpty()) {
            items.joinToString("\n") { Json.write(it) }
        } else {
            Json.write(envelope.toJson())
        }
    }

    private fun rowsOf(envelope: Envelope): List<JsonValue> {
        val data = envelope.data
        return when {
            data is JsonValue.Arr -> data.items
            data is JsonValue.Obj && data.fields["items"] is JsonValue.Arr ->
                (data.fields["items"] as JsonValue.Arr).items
            data is JsonValue.Obj -> listOf(data)
            else -> emptyList()
        }
    }

    private fun delimited(
        envelope: Envelope,
        delimiter: Char,
    ): String {
        if (!envelope.ok) return Json.write(envelope.toJson())
        val rows = rowsOf(envelope).filterIsInstance<JsonValue.Obj>()
        if (rows.isEmpty()) return ""
        val keys = rows.flatMap { it.fields.keys }.distinct()

        fun cell(raw: String): String =
            if (delimiter == ',' && raw.any { it in ",\"\n" }) {
                "\"" + raw.replace("\"", "\"\"") + "\""
            } else {
                raw.replace(delimiter, ' ').replace("\n", " ")
            }
        val sb = StringBuilder()
        sb.append(keys.joinToString(delimiter.toString()) { cell(it) }).append('\n')
        for (row in rows) {
            sb
                .append(
                    keys.joinToString(delimiter.toString()) {
                        cell(row.fields[it]?.display() ?: "")
                    },
                ).append('\n')
        }
        return sb.toString().trimEnd('\n')
    }

    private fun human(
        envelope: Envelope,
        options: Options,
    ): String {
        val sb = StringBuilder()
        for (warning in envelope.warnings) {
            val line = "warning: $warning"
            sb.append(if (options.color) Ansi.warning(line) else line).append('\n')
        }
        if (!envelope.ok) {
            val error = envelope.error
            if (error != null) {
                val head = "error[${error.code}]: ${error.message}"
                sb.append(if (options.color) Ansi.error(head) else head).append('\n')
                error.hint?.let { sb.append("  hint: $it\n") }
                for ((k, v) in error.details) sb.append("  $k: $v\n")
            }
            return sb.toString().trimEnd('\n')
        }
        val data = envelope.data
        when {
            data is JsonValue.Obj && data.fields["items"] is JsonValue.Arr -> {
                val items = (data.fields["items"] as JsonValue.Arr).items
                if (items.isEmpty()) {
                    sb.append("(no results)\n")
                } else {
                    sb
                        .append(
                            Table
                                .fromJson(items, options.fields, options.width)
                                .render(options.tableStyle, options.color, options.width),
                        ).append('\n')
                }
                val total = data.long("total")
                if (total != null) {
                    sb.append("${items.size} of $total\n")
                }
                data.str("nextCursor")?.let { sb.append("next: --cursor $it\n") }
            }
            data is JsonValue.Arr ->
                sb
                    .append(
                        Table
                            .fromJson(data.items, options.fields, options.width)
                            .render(options.tableStyle, options.color, options.width),
                    ).append('\n')
            data is JsonValue.Obj -> sb.append(keyValues(data, options.color)).append('\n')
            data is JsonValue.Str -> sb.append(data.value).append('\n')
            data == JsonValue.Null -> {}
            else -> sb.append(data.display()).append('\n')
        }
        return sb.toString().trimEnd('\n')
    }

    /** Aligned key: value block; nested objects indent, arrays of scalars inline. */
    fun keyValues(
        obj: JsonValue.Obj,
        color: Boolean = false,
        indent: Int = 0,
    ): String {
        val width = obj.fields.keys.maxOfOrNull { it.length } ?: 0
        val sb = StringBuilder()
        for ((key, value) in obj.fields) {
            val label = " ".repeat(indent) + key.padEnd(width)
            val styledLabel = if (color) Ansi.muted(label) else label
            when (value) {
                is JsonValue.Obj -> {
                    sb.append(styledLabel).append(":\n")
                    sb.append(keyValues(value, color, indent + 2)).append('\n')
                }
                is JsonValue.Arr -> {
                    if (value.items.all { it !is JsonValue.Obj && it !is JsonValue.Arr }) {
                        sb
                            .append(styledLabel)
                            .append("  ")
                            .append(value.items.joinToString(", ") { it.display() })
                            .append('\n')
                    } else {
                        sb.append(styledLabel).append(":\n")
                        value.items.forEachIndexed { idx, item ->
                            if (item is JsonValue.Obj) {
                                sb.append(keyValues(item, color, indent + 2)).append('\n')
                            } else {
                                sb
                                    .append(" ".repeat(indent + 2))
                                    .append("- ")
                                    .append(item.display())
                                    .append('\n')
                            }
                            if (idx < value.items.lastIndex && item is JsonValue.Obj) {
                                sb.append('\n')
                            }
                        }
                    }
                }
                else ->
                    sb
                        .append(styledLabel)
                        .append("  ")
                        .append(statusColored(value.display(), color))
                        .append('\n')
            }
        }
        return sb.toString().trimEnd('\n')
    }

    /** Color well-known status words when color is on. */
    fun statusColored(
        text: String,
        color: Boolean,
    ): String {
        if (!color) return text
        return when (text.lowercase()) {
            "done", "ok", "published", "active", "ready", "passed" -> Ansi.success(text)
            "failed", "error", "blocked", "rejected" -> Ansi.error(text)
            "running", "rendering", "queued", "pending", "scheduled" -> Ansi.warning(text)
            "draft", "paused", "archived", "cancelled" -> Ansi.muted(text)
            else -> text
        }
    }

    /** YAML writer for the JSON model (block style, quoted when ambiguous). */
    fun yaml(
        value: JsonValue,
        indent: Int = 0,
    ): String {
        val pad = " ".repeat(indent)
        return when (value) {
            is JsonValue.Obj -> {
                if (value.fields.isEmpty()) {
                    "{}"
                } else {
                    value.fields.entries.joinToString("\n") { (k, v) ->
                        when (v) {
                            is JsonValue.Obj, is JsonValue.Arr ->
                                if ((v is JsonValue.Obj && v.fields.isEmpty()) ||
                                    (v is JsonValue.Arr && v.items.isEmpty())
                                ) {
                                    "$pad$k: ${yaml(v)}"
                                } else {
                                    "$pad$k:\n${yaml(v, indent + 2)}"
                                }
                            else -> "$pad$k: ${yamlScalar(v)}"
                        }
                    }
                }
            }
            is JsonValue.Arr -> {
                if (value.items.isEmpty()) {
                    "[]"
                } else {
                    value.items.joinToString("\n") { item ->
                        when (item) {
                            is JsonValue.Obj, is JsonValue.Arr ->
                                "$pad- ${yaml(item, indent + 2).trimStart()}"
                            else -> "$pad- ${yamlScalar(item)}"
                        }
                    }
                }
            }
            else -> yamlScalar(value)
        }
    }

    private fun yamlScalar(value: JsonValue): String =
        when (value) {
            JsonValue.Null -> "null"
            is JsonValue.Bool -> value.value.toString()
            is JsonValue.Num -> value.render()
            is JsonValue.Str -> {
                val s = value.value
                val needsQuote =
                    s.isEmpty() ||
                        s != s.trim() ||
                        s.lowercase() in setOf("true", "false", "null", "yes", "no", "~") ||
                        s.toDoubleOrNull() != null ||
                        s.any { it in ":#{}[],&*!|>'\"%@`" } ||
                        s.startsWith("- ")
                if (needsQuote) Json.quote(s) else s
            }
            else -> value.display()
        }
}

/** Deterministic progress/spinner/chart primitives (time is a parameter). */
object Progress {
    private val spinnerFrames = listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏")
    private val asciiSpinner = listOf("|", "/", "-", "\\")

    fun spinnerFrame(
        tick: Long,
        unicode: Boolean = true,
    ): String {
        val frames = if (unicode) spinnerFrames else asciiSpinner
        return frames[((tick % frames.size) + frames.size).toInt() % frames.size]
    }

    /** `[██████░░░░] 60%` with eighth-block partial cells when unicode. */
    fun bar(
        fraction: Double,
        width: Int = 24,
        unicode: Boolean = true,
        color: Boolean = false,
    ): String {
        val f = fraction.coerceIn(0.0, 1.0)
        val inner =
            if (unicode) {
                val eighths = listOf(" ", "▏", "▎", "▍", "▌", "▋", "▊", "▉")
                val totalEighths = (f * width * 8).roundToInt()
                val full = totalEighths / 8
                val rem = totalEighths % 8
                buildString {
                    append("█".repeat(full))
                    if (full < width) {
                        append(eighths[rem])
                        append("░".repeat(width - full - 1))
                    }
                }
            } else {
                val filled = (f * width).roundToInt()
                "#".repeat(filled) + "-".repeat(width - filled)
            }
        val pct = "%3d%%".format((f * 100).roundToInt())
        val rendered = "[$inner] $pct"
        return if (color) Ansi.accent(rendered) else rendered
    }

    fun etaLabel(
        done: Long,
        total: Long,
        elapsedMs: Long,
    ): String {
        if (done <= 0 || total <= 0 || elapsedMs <= 0) return "eta --"
        if (done >= total) return "eta 0s"
        val perUnit = elapsedMs.toDouble() / done
        val remaining = ((total - done) * perUnit).toLong()
        return "eta " + Validate.formatDurationMs(remaining)
    }

    fun rateLabel(
        done: Long,
        elapsedMs: Long,
        unit: String = "frames",
    ): String {
        if (elapsedMs <= 0) return "-- $unit/s"
        val rate = done * 1000.0 / elapsedMs
        return if (rate >= 100) {
            "%.0f %s/s".format(rate, unit)
        } else {
            "%.1f %s/s".format(rate, unit)
        }
    }

    private val sparkBlocks = listOf("▁", "▂", "▃", "▄", "▅", "▆", "▇", "█")

    fun sparkline(values: List<Double>): String {
        if (values.isEmpty()) return ""
        val minV = values.min()
        val maxV = values.max()
        if (maxV == minV) return sparkBlocks[3].repeat(values.size)
        return values.joinToString("") { v ->
            val idx = ((v - minV) / (maxV - minV) * (sparkBlocks.size - 1)).roundToInt()
            sparkBlocks[idx.coerceIn(0, sparkBlocks.lastIndex)]
        }
    }

    /** Horizontal bar chart lines: label, bar, value. */
    fun barChart(
        data: List<Pair<String, Double>>,
        width: Int = 30,
    ): List<String> {
        if (data.isEmpty()) return emptyList()
        val labelWidth = data.maxOf { TextUtil.displayWidth(it.first) }
        val maxV = max(data.maxOf { it.second }, 0.0001)
        return data.map { (label, value) ->
            val filled = (value / maxV * width).roundToInt().coerceIn(0, width)
            TextUtil.padEndVisible(label, labelWidth) + " " +
                "█".repeat(filled) + "░".repeat(width - filled) + " " +
                if (value == value.toLong().toDouble()) {
                    value.toLong().toString()
                } else {
                    "%.1f".format(value)
                }
        }
    }

    /** Vertical histogram with [height] rows, for analytics in the TUI. */
    fun histogram(
        values: List<Double>,
        height: Int = 6,
    ): List<String> {
        if (values.isEmpty() || height < 1) return emptyList()
        val maxV = max(values.max(), 0.0001)
        val rows = mutableListOf<String>()
        for (level in height downTo 1) {
            val threshold = maxV * level / height
            val half = maxV * (level - 0.5) / height
            rows.add(
                values.joinToString("") { v ->
                    when {
                        v >= threshold -> "█"
                        v >= half -> "▄"
                        else -> " "
                    }
                },
            )
        }
        return rows
    }
}

/** Tree rendering for project/video/version hierarchies. */
data class TreeNode(
    val label: String,
    val detail: String = "",
    val children: List<TreeNode> = emptyList(),
)

fun renderTree(
    root: TreeNode,
    unicode: Boolean = true,
): String {
    val sb = StringBuilder()

    fun line(node: TreeNode) = node.label + if (node.detail.isNotEmpty()) "  ${node.detail}" else ""
    sb.append(line(root)).append('\n')

    fun walk(
        node: TreeNode,
        prefix: String,
    ) {
        node.children.forEachIndexed { idx, child ->
            val last = idx == node.children.lastIndex
            val branch = if (unicode) (if (last) "└─ " else "├─ ") else (if (last) "`- " else "|- ")
            sb
                .append(prefix)
                .append(branch)
                .append(line(child))
                .append('\n')
            walk(
                child,
                prefix +
                    if (unicode) {
                        (if (last) "   " else "│  ")
                    } else {
                        (if (last) "   " else "|  ")
                    },
            )
        }
    }
    walk(root, "")
    return sb.toString().trimEnd('\n')
}

/** Pager model: split long output into screens with a position footer. */
object Pager {
    fun pages(
        text: String,
        pageHeight: Int,
    ): List<String> {
        require(pageHeight >= 2) { "pageHeight must be >= 2" }
        val lines = text.lines()
        if (lines.size <= pageHeight) return listOf(text)
        val body = pageHeight - 1
        val chunks = lines.chunked(body)
        return chunks.mapIndexed { idx, chunk ->
            chunk.joinToString("\n") +
                "\n-- page ${idx + 1}/${chunks.size} (q to quit, space for next) --"
        }
    }
}

/** Structured log line; timestamps come from the caller's clock. */
fun formatLogLine(
    level: Severity,
    message: String,
    epochMs: Long,
    fields: Map<String, String> = emptyMap(),
    format: OutputFormat = OutputFormat.HUMAN,
): String =
    if (format == OutputFormat.JSON || format == OutputFormat.NDJSON) {
        Json.write(
            jsonObj {
                "ts" to epochMs
                "level" to level.name.lowercase()
                "msg" to message
                for ((k, v) in fields) put(k, v)
            },
        )
    } else {
        val base = "[${level.name.lowercase()}] $message"
        if (fields.isEmpty()) {
            base
        } else {
            base + " " + fields.entries.joinToString(" ") { "${it.key}=${it.value}" }
        }
    }
