package com.rotalex.videostudio.core.engine.collab

/**
 * Minimal deterministic JSON writer/parser for collab payloads (webhooks,
 * MCP/tool output, export). Sorted object keys, strict parser with position
 * errors. A host may swap in kotlinx.serialization behind these shapes;
 * see docs/numero-105.md for the library assessment.
 */

sealed interface JsonValue {
    data object Null : JsonValue

    data class Bool(
        val value: Boolean,
    ) : JsonValue

    data class Num(
        val value: Long,
    ) : JsonValue

    data class Real(
        val value: Double,
    ) : JsonValue

    data class Str(
        val value: String,
    ) : JsonValue

    data class Arr(
        val items: List<JsonValue>,
    ) : JsonValue

    data class Obj(
        val fields: Map<String, JsonValue>,
    ) : JsonValue

    fun render(): String = JsonCodec.render(this)

    operator fun get(key: String): JsonValue? = (this as? Obj)?.fields?.get(key)

    fun asString(): String? = (this as? Str)?.value

    fun asLong(): Long? =
        when (this) {
            is Num -> value
            is Real -> value.toLong()
            else -> null
        }

    fun asList(): List<JsonValue> = (this as? Arr)?.items ?: emptyList()
}

object JsonCodec {
    fun render(value: JsonValue): String = buildString { renderInto(value) }

    private fun StringBuilder.renderInto(value: JsonValue) {
        when (value) {
            JsonValue.Null -> append("null")
            is JsonValue.Bool -> append(if (value.value) "true" else "false")
            is JsonValue.Num -> append(value.value)
            is JsonValue.Real -> {
                require(value.value.isFinite()) { "non-finite numbers are not JSON" }
                append(value.value.toString())
            }
            is JsonValue.Str -> appendQuoted(value.value)
            is JsonValue.Arr -> {
                append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) append(',')
                    renderInto(item)
                }
                append(']')
            }
            is JsonValue.Obj -> {
                append('{')
                value.fields.entries.sortedBy { it.key }.forEachIndexed { index, (key, field) ->
                    if (index > 0) append(',')
                    appendQuoted(key)
                    append(':')
                    renderInto(field)
                }
                append('}')
            }
        }
    }

    private fun StringBuilder.appendQuoted(raw: String) {
        append('"')
        for (c in raw) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    data class ParseError(
        val position: Int,
        val message: String,
    )

    sealed interface ParseResult {
        data class Ok(
            val value: JsonValue,
        ) : ParseResult

        data class Failed(
            val error: ParseError,
        ) : ParseResult
    }

    fun parse(text: String): ParseResult {
        val parser = Parser(text)
        return try {
            parser.skipWhitespace()
            val value = parser.parseValue()
            parser.skipWhitespace()
            if (!parser.atEnd()) parser.fail("trailing characters")
            ParseResult.Ok(value)
        } catch (e: ParseException) {
            ParseResult.Failed(ParseError(e.position, e.message ?: "parse error"))
        }
    }

    private class ParseException(
        val position: Int,
        message: String,
    ) : Exception(message)

    private class Parser(
        private val text: String,
    ) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun fail(message: String): Nothing = throw ParseException(pos, message)

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else fail("unexpected end")

        private fun expect(c: Char) {
            if (peek() != c) fail("expected '$c'")
            pos++
        }

        private fun expectLiteral(literal: String) {
            if (!text.startsWith(literal, pos)) fail("expected $literal")
            pos += literal.length
        }

        fun parseValue(): JsonValue =
            when (peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> {
                    expectLiteral("true")
                    JsonValue.Bool(true)
                }
                'f' -> {
                    expectLiteral("false")
                    JsonValue.Bool(false)
                }
                'n' -> {
                    expectLiteral("null")
                    JsonValue.Null
                }
                else -> parseNumber()
            }

        private fun parseObject(): JsonValue {
            expect('{')
            skipWhitespace()
            val fields = LinkedHashMap<String, JsonValue>()
            if (peek() == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                fields[key] = parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonValue.Obj(fields)
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(): JsonValue {
            expect('[')
            skipWhitespace()
            val items = mutableListOf<JsonValue>()
            if (peek() == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                skipWhitespace()
                items.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonValue.Arr(items)
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                if (pos >= text.length) fail("unterminated string")
                val c = text[pos++]
                when (c) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        if (pos >= text.length) fail("unterminated escape")
                        when (val escaped = text[pos++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'u' -> {
                                if (pos + 4 > text.length) fail("bad unicode escape")
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: fail("bad unicode escape")
                                builder.append(code.toChar())
                                pos += 4
                            }
                            else -> fail("bad escape \\$escaped")
                        }
                    }
                    else -> builder.append(c)
                }
            }
        }

        private fun parseNumber(): JsonValue {
            val start = pos
            if (peek() == '-') pos++
            while (pos < text.length && text[pos].isDigit()) pos++
            var real = false
            if (pos < text.length && text[pos] == '.') {
                real = true
                pos++
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                real = true
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            if (raw.isEmpty() || raw == "-") fail("invalid number")
            return if (real) {
                JsonValue.Real(raw.toDoubleOrNull() ?: fail("invalid number"))
            } else {
                JsonValue.Num(raw.toLongOrNull() ?: fail("invalid number"))
            }
        }
    }
}

/** JSON shapes for collab entities (export / tool output). */
object CollabJson {
    fun thread(thread: CommentThread): JsonValue =
        JsonValue.Obj(
            buildMap {
                put("id", JsonValue.Str(thread.id.value))
                put("videoId", JsonValue.Str(thread.videoId.value))
                put("title", JsonValue.Str(thread.title))
                put("kind", JsonValue.Str(thread.kind.name))
                put("priority", JsonValue.Str(thread.priority.name))
                put("status", JsonValue.Str(thread.status.name))
                put("anchor", JsonValue.Str(AnchorCodec.encodeToString(thread.anchor)))
                put("createdBy", JsonValue.Str(thread.createdBy.value))
                put("createdAtMicros", JsonValue.Num(thread.createdAtMicros))
                thread.assigneeId?.let { put("assigneeId", JsonValue.Str(it.value)) }
                put("tags", JsonValue.Arr(thread.tags.sorted().map { JsonValue.Str(it) }))
                put("orphaned", JsonValue.Bool(thread.orphaned))
                put("comments", JsonValue.Arr(thread.visibleComments.map { comment(it) }))
            },
        )

    fun comment(comment: Comment): JsonValue =
        JsonValue.Obj(
            buildMap {
                put("id", JsonValue.Str(comment.id.value))
                put("authorId", JsonValue.Str(comment.authorId.value))
                put("body", JsonValue.Str(comment.body))
                put("createdAtMicros", JsonValue.Num(comment.createdAtMicros))
                put("version", JsonValue.Num(comment.version.toLong()))
                put(
                    "mentions",
                    JsonValue.Arr(
                        comment.mentionedUsers
                            .sortedBy { it.value }
                            .map { JsonValue.Str(it.value) },
                    ),
                )
            },
        )

    fun round(round: ReviewRound): JsonValue =
        JsonValue.Obj(
            buildMap {
                put("id", JsonValue.Str(round.id.value))
                put("videoId", JsonValue.Str(round.videoId.value))
                put("versionLabel", JsonValue.Str(round.versionLabel))
                put("versionHash", JsonValue.Str(round.versionHash))
                put("status", JsonValue.Str(round.status.name))
                put("roundNumber", JsonValue.Num(round.roundNumber.toLong()))
                put("completionPermille", JsonValue.Num(round.completionPermille().toLong()))
                put(
                    "participants",
                    JsonValue.Arr(
                        round.participants.map { participant ->
                            JsonValue.Obj(
                                mapOf(
                                    "userId" to JsonValue.Str(participant.userId.value),
                                    "decision" to JsonValue.Str(participant.decision.name),
                                    "required" to JsonValue.Bool(participant.required),
                                ),
                            )
                        },
                    ),
                )
            },
        )

    fun gateOutcome(outcome: GateOutcome): JsonValue =
        JsonValue.Obj(
            mapOf(
                "status" to JsonValue.Str(outcome.status.name),
                "progressPermille" to JsonValue.Num(outcome.progressPermille.toLong()),
                "score" to JsonValue.Num(outcome.score.toLong()),
                "neededScore" to JsonValue.Num(outcome.neededScore.toLong()),
                "reasons" to JsonValue.Arr(outcome.reasons.map { JsonValue.Str(it) }),
                "missingApprovers" to JsonValue.Arr(outcome.missingApprovers.map { JsonValue.Str(it.value) }),
            ),
        )
}
