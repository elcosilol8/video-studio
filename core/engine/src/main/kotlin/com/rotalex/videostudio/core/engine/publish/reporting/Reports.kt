package com.rotalex.videostudio.core.engine.publish.reporting

import com.rotalex.videostudio.core.engine.publish.calendar.PlannedPost
import com.rotalex.videostudio.core.engine.publish.calendar.SlotOccurrence
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.core.formatCompactCount
import com.rotalex.videostudio.core.engine.publish.core.formatDecimal
import com.rotalex.videostudio.core.engine.publish.core.formatIsoInstant
import com.rotalex.videostudio.core.engine.publish.core.formatIsoUtc
import com.rotalex.videostudio.core.engine.publish.core.formatPercent
import com.rotalex.videostudio.core.engine.publish.decision.Recommendation
import com.rotalex.videostudio.core.engine.publish.decision.RecommendationPriority
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregate
import com.rotalex.videostudio.core.engine.publish.metrics.PeriodComparison

/**
 * Reporting and interchange: human digests (Markdown/plain), machine exports
 * (JSON/CSV) and calendar interchange (ICS). Serialisers here are deliberately
 * small and dependency-free; the production binding is kotlinx-serialization
 * behind the same shapes (see docs/numero-95.md), and these writers double as
 * the golden-format reference its output is checked against.
 */

/** Minimal JSON value model with deterministic rendering. */
sealed interface JsonValue {
    fun render(indent: Int = 0): String

    data class Obj(
        val fields: List<Pair<String, JsonValue>>,
    ) : JsonValue {
        override fun render(indent: Int): String {
            if (fields.isEmpty()) return "{}"
            val pad = "  ".repeat(indent + 1)
            val closingPad = "  ".repeat(indent)
            val body =
                fields.joinToString(",\n") { (key, value) ->
                    "$pad${Str(key).render()}: ${value.render(indent + 1)}"
                }
            return "{\n$body\n$closingPad}"
        }
    }

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue {
        override fun render(indent: Int): String {
            if (items.isEmpty()) return "[]"
            if (items.all { it is Num || it is Bool || it is Null }) {
                return "[" + items.joinToString(", ") { it.render(indent) } + "]"
            }
            val pad = "  ".repeat(indent + 1)
            val closingPad = "  ".repeat(indent)
            val body = items.joinToString(",\n") { "$pad${it.render(indent + 1)}" }
            return "[\n$body\n$closingPad]"
        }
    }

    data class Str(
        val value: String,
    ) : JsonValue {
        override fun render(indent: Int): String = "\"" + escapeJson(value) + "\""
    }

    data class Num(
        val value: Double,
    ) : JsonValue {
        override fun render(indent: Int): String =
            when {
                value.isNaN() || value.isInfinite() -> "null"
                value == value.toLong().toDouble() && kotlin.math.abs(value) < 1e15 ->
                    value.toLong().toString()
                else -> formatDecimal(value, 6).trimEnd('0').trimEnd('.')
            }
    }

    data class Bool(
        val value: Boolean,
    ) : JsonValue {
        override fun render(indent: Int): String = value.toString()
    }

    data object Null : JsonValue {
        override fun render(indent: Int): String = "null"
    }
}

fun escapeJson(text: String): String =
    buildString {
        for (char in text) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else ->
                    if (char < ' ') {
                        append("\\u")
                        append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        append(char)
                    }
            }
        }
    }

/** Small strict JSON parser for import paths (metrics, calendar files). */
object JsonParser {
    fun parse(text: String): JsonValue? {
        val cursor = Cursor(text)
        val value = cursor.parseValue() ?: return null
        cursor.skipWhitespace()
        return if (cursor.atEnd()) value else null
    }

    private class Cursor(
        private val text: String,
    ) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun parseValue(): JsonValue? {
            skipWhitespace()
            if (atEnd()) return null
            return when (text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()?.let { JsonValue.Str(it) }
                't' -> parseLiteral("true", JsonValue.Bool(true))
                'f' -> parseLiteral("false", JsonValue.Bool(false))
                'n' -> parseLiteral("null", JsonValue.Null)
                else -> parseNumber()
            }
        }

        private fun parseLiteral(
            word: String,
            value: JsonValue,
        ): JsonValue? {
            if (!text.startsWith(word, index)) return null
            index += word.length
            return value
        }

        private fun parseObject(): JsonValue? {
            index++ // {
            val fields = mutableListOf<Pair<String, JsonValue>>()
            skipWhitespace()
            if (!atEnd() && text[index] == '}') {
                index++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = parseString() ?: return null
                skipWhitespace()
                if (atEnd() || text[index] != ':') return null
                index++
                val value = parseValue() ?: return null
                fields += key to value
                skipWhitespace()
                if (atEnd()) return null
                when (text[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return JsonValue.Obj(fields)
                    }
                    else -> return null
                }
            }
        }

        private fun parseArray(): JsonValue? {
            index++ // [
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!atEnd() && text[index] == ']') {
                index++
                return JsonValue.Arr(items)
            }
            while (true) {
                val value = parseValue() ?: return null
                items += value
                skipWhitespace()
                if (atEnd()) return null
                when (text[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return JsonValue.Arr(items)
                    }
                    else -> return null
                }
            }
        }

        private fun parseString(): String? {
            if (atEnd() || text[index] != '"') return null
            index++
            val builder = StringBuilder()
            while (index < text.length) {
                val char = text[index++]
                when (char) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (index >= text.length) return null
                        when (val escaped = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'u' -> {
                                if (index + 4 > text.length) return null
                                val hex = text.substring(index, index + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                builder.append(code.toChar())
                                index += 4
                            }
                            else -> return null
                        }
                    }
                    else -> builder.append(char)
                }
            }
            return null
        }

        private fun parseNumber(): JsonValue? {
            val start = index
            if (!atEnd() && text[index] == '-') index++
            var sawDigit = false
            while (!atEnd() && (text[index].isDigit() || text[index] in ".eE+-")) {
                if (text[index].isDigit()) sawDigit = true
                index++
            }
            if (!sawDigit) return null
            val number = text.substring(start, index).toDoubleOrNull() ?: return null
            return JsonValue.Num(number)
        }
    }
}

fun JsonValue.objField(name: String): JsonValue? = (this as? JsonValue.Obj)?.fields?.firstOrNull { it.first == name }?.second

fun JsonValue.asString(): String? = (this as? JsonValue.Str)?.value

fun JsonValue.asDouble(): Double? = (this as? JsonValue.Num)?.value

fun JsonValue.asList(): List<JsonValue> = (this as? JsonValue.Arr)?.items ?: emptyList()

/** RFC 4180 CSV writing and parsing (quoted fields, embedded commas/newlines). */
object Csv {
    fun render(rows: List<List<String>>): String = rows.joinToString("\r\n") { row -> row.joinToString(",") { escape(it) } } + "\r\n"

    fun escape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }

    fun parse(content: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        var field = StringBuilder()
        var inQuotes = false
        var index = 0
        val text = content.replace("\r\n", "\n")
        while (index < text.length) {
            val char = text[index]
            when {
                inQuotes && char == '"' -> {
                    if (index + 1 < text.length && text[index + 1] == '"') {
                        field.append('"')
                        index++
                    } else {
                        inQuotes = false
                    }
                }
                inQuotes -> field.append(char)
                char == '"' && field.isEmpty() -> inQuotes = true
                char == ',' -> {
                    row += field.toString()
                    field = StringBuilder()
                }
                char == '\n' -> {
                    row += field.toString()
                    field = StringBuilder()
                    if (row.any { it.isNotEmpty() }) rows += row
                    row = mutableListOf()
                }
                else -> field.append(char)
            }
            index++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row += field.toString()
            if (row.any { it.isNotEmpty() }) rows += row
        }
        return rows
    }
}

/** iCalendar export of planned posts/slots for external calendar apps. */
object IcsExporter {
    fun exportPosts(
        posts: List<PlannedPost>,
        calendarName: String,
        generatedAtEpochSecond: Long,
        durationMinutes: Int = 30,
    ): String {
        val builder = StringBuilder()
        builder.appendLine("BEGIN:VCALENDAR")
        builder.appendLine("VERSION:2.0")
        builder.appendLine("PRODID:-//video-studio//publish//ES")
        builder.appendLine("X-WR-CALNAME:" + escapeText(calendarName))
        for (post in posts.sortedBy { it.epochSecond }) {
            builder.appendLine("BEGIN:VEVENT")
            builder.appendLine("UID:${post.id}@video-studio")
            builder.appendLine("DTSTAMP:" + icsTimestamp(generatedAtEpochSecond))
            builder.appendLine("DTSTART:" + icsTimestamp(post.epochSecond))
            builder.appendLine("DTEND:" + icsTimestamp(post.epochSecond + durationMinutes * 60L))
            builder.appendLine(
                "SUMMARY:" +
                    escapeText(
                        "Publish ${post.videoId} on ${post.platforms.joinToString { it.id }}",
                    ),
            )
            if (post.topic.isNotBlank()) {
                builder.appendLine("DESCRIPTION:" + escapeText(post.topic))
            }
            builder.appendLine("END:VEVENT")
        }
        builder.appendLine("END:VCALENDAR")
        return foldLines(builder.toString())
    }

    fun exportSlots(
        slots: List<SlotOccurrence>,
        calendarName: String,
        generatedAtEpochSecond: Long,
    ): String {
        val posts =
            slots.map { slot ->
                PlannedPost(
                    id = slot.key.replace(Regex("[^A-Za-z0-9-]"), "-"),
                    accountId = slot.accountId,
                    videoId = slot.label.ifBlank { slot.ruleId },
                    platforms = slot.platforms,
                    epochSecond = slot.epochSecond,
                    slotKey = slot.key,
                )
            }
        return exportPosts(posts, calendarName, generatedAtEpochSecond)
    }

    /** UTC timestamp in iCalendar basic format: 20261230T100000Z. */
    fun icsTimestamp(epochSecond: Long): String {
        val iso = formatIsoUtc(epochSecond) // 2026-12-30T10:00:00Z
        return iso.replace("-", "").replace(":", "")
    }

    fun escapeText(text: String): String =
        text
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\n", "\\n")

    /** Folds lines at 75 octets per RFC 5545 (continuation starts with space). */
    fun foldLines(content: String): String {
        val result = StringBuilder()
        for (line in content.lines()) {
            if (line.isEmpty()) continue
            var remaining = line
            var first = true
            while (remaining.length > if (first) 75 else 74) {
                val cut = if (first) 75 else 74
                if (!first) result.append(' ')
                result.appendLine(remaining.substring(0, cut))
                remaining = remaining.substring(cut)
                first = false
            }
            if (!first) result.append(' ')
            result.appendLine(remaining)
        }
        return result.toString()
    }
}

/** Weekly digest and comparison reports in Markdown. */
object ReportBuilder {
    fun weeklyDigest(
        accountLabel: String,
        windowLabel: String,
        aggregate: MetricAggregate,
        comparison: PeriodComparison?,
        recommendations: List<Recommendation>,
        language: String = "es",
    ): String {
        val builder = StringBuilder()
        builder.appendLine("# ${title(language)} — $accountLabel")
        builder.appendLine()
        builder.appendLine(windowLabel)
        builder.appendLine()
        builder.appendLine("| ${metricHeader(language)} | ${valueHeader(language)} |")
        builder.appendLine("|---|---:|")
        builder.appendLine("| Views | ${formatCompactCount(aggregate.views.toLong())} |")
        builder.appendLine("| Interactions | ${formatCompactCount(aggregate.interactions.toLong())} |")
        builder.appendLine("| Engagement | ${formatPercent(aggregate.engagementRate)} |")
        builder.appendLine("| Shares | ${formatCompactCount(aggregate.value("shares").toLong())} |")
        builder.appendLine("| Saves | ${formatCompactCount(aggregate.value("saves").toLong())} |")
        builder.appendLine("| Follows | ${formatCompactCount(aggregate.value("follows").toLong())} |")
        builder.appendLine(
            "| Completion | ${formatPercent(aggregate.value("completion_rate"))} |",
        )
        if (comparison != null) {
            builder.appendLine()
            builder.appendLine("## ${comparisonHeader(language)}")
            builder.appendLine()
            for (delta in comparison.deltas.filter { it.absoluteChange != 0.0 }) {
                val arrow =
                    when {
                        delta.improved -> "▲"
                        delta.absoluteChange == 0.0 -> "="
                        else -> "▼"
                    }
                builder.appendLine(
                    "- $arrow ${delta.metricId}: ${formatDecimal(delta.before, 1)} → " +
                        "${formatDecimal(delta.after, 1)} (${formatPercent(delta.relativeChange)})",
                )
            }
        }
        if (recommendations.isNotEmpty()) {
            builder.appendLine()
            builder.appendLine("## ${recommendationsHeader(language)}")
            builder.appendLine()
            for (recommendation in recommendations) {
                val marker =
                    when (recommendation.priority) {
                        RecommendationPriority.HIGH -> "🔴"
                        RecommendationPriority.MEDIUM -> "🟡"
                        RecommendationPriority.LOW -> "⚪"
                    }
                builder.appendLine("- $marker **${recommendation.title}**: ${recommendation.action}")
            }
        }
        return builder.toString().trimEnd() + "\n"
    }

    /** Short plain-text digest for chat delivery (no Markdown tables). */
    fun chatDigest(
        accountLabel: String,
        aggregate: MetricAggregate,
        recommendations: List<Recommendation>,
        zone: ZoneRules,
        generatedAtEpochSecond: Long,
    ): String {
        val builder = StringBuilder()
        builder.appendLine("$accountLabel · ${formatIsoInstant(generatedAtEpochSecond, zone)}")
        builder.appendLine(
            "Views ${formatCompactCount(aggregate.views.toLong())} · " +
                "interactions ${formatCompactCount(aggregate.interactions.toLong())} · " +
                "engagement ${formatPercent(aggregate.engagementRate)}",
        )
        val top = recommendations.firstOrNull()
        if (top != null) {
            builder.appendLine("Next: ${top.title} — ${top.action}")
        }
        return builder.toString().trimEnd()
    }

    fun metricsCsv(
        aggregates: List<MetricAggregate>,
        metricIds: List<String>,
    ): String {
        val header = listOf("key", "posts") + metricIds
        val rows =
            aggregates.map { aggregate ->
                listOf(aggregate.key, aggregate.snapshotCount.toString()) +
                    metricIds.map { formatDecimal(aggregate.value(it), 4) }
            }
        return Csv.render(listOf(header) + rows)
    }

    fun aggregateJson(aggregate: MetricAggregate): String =
        JsonValue
            .Obj(
                listOf(
                    "key" to JsonValue.Str(aggregate.key),
                    "posts" to JsonValue.Num(aggregate.snapshotCount.toDouble()),
                    "metrics" to
                        JsonValue.Obj(
                            aggregate.values.entries
                                .sortedBy { it.key }
                                .map { (metricId, value) -> metricId to JsonValue.Num(value) },
                        ),
                    "engagement_rate" to JsonValue.Num(aggregate.engagementRate),
                ),
            ).render()

    private fun title(language: String): String =
        when (language) {
            "en" -> "Weekly report"
            "pt" -> "Relatório semanal"
            else -> "Reporte semanal"
        }

    private fun metricHeader(language: String): String =
        when (language) {
            "en" -> "Metric"
            "pt" -> "Métrica"
            else -> "Métrica"
        }

    private fun valueHeader(language: String): String =
        when (language) {
            "en" -> "Value"
            "pt" -> "Valor"
            else -> "Valor"
        }

    private fun comparisonHeader(language: String): String =
        when (language) {
            "en" -> "Versus previous period"
            "pt" -> "Contra o período anterior"
            else -> "Contra el período anterior"
        }

    private fun recommendationsHeader(language: String): String =
        when (language) {
            "en" -> "Recommendations"
            "pt" -> "Recomendações"
            else -> "Recomendaciones"
        }
}
