package com.rotalex.videostudio.core.engine.cli2

/**
 * List querying for every `list` command: filter expressions, multi-key
 * sorting, field projection, offset/cursor pagination and aggregation.
 *
 * Filter grammar:
 * ```
 * expr    := or
 * or      := and ("or" and)*
 * and     := unary ("and" unary)*
 * unary   := "not" unary | "(" expr ")" | predicate
 * predicate := field op value | field "in" "(" value,... ")" | "exists" field
 * op      := = != < <= > >= ~ (regex) *= (contains) ^= (starts) $= (ends)
 * value   := 'string' | "string" | number | true | false | bare-word
 * ```
 */
sealed class FilterExpr {
    data class Compare(
        val field: String,
        val op: String,
        val value: String,
    ) : FilterExpr()

    data class InList(
        val field: String,
        val values: List<String>,
    ) : FilterExpr()

    data class Exists(
        val field: String,
    ) : FilterExpr()

    data class And(
        val left: FilterExpr,
        val right: FilterExpr,
    ) : FilterExpr()

    data class Or(
        val left: FilterExpr,
        val right: FilterExpr,
    ) : FilterExpr()

    data class Not(
        val inner: FilterExpr,
    ) : FilterExpr()
}

class FilterParseException(
    message: String,
    val position: Int,
) : RuntimeException(message)

object FilterParser {
    fun parse(input: String): FilterExpr {
        val tokens = lex(input)
        if (tokens.isEmpty()) throw FilterParseException("empty filter", 0)
        val parser = Parser(tokens)
        val expr = parser.parseOr()
        if (parser.hasNext()) {
            throw FilterParseException("unexpected '${parser.peek()}'", parser.position())
        }
        return expr
    }

    private data class Tok(
        val text: String,
        val pos: Int,
        val quoted: Boolean = false,
    )

    private fun lex(input: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c.isWhitespace() -> i++
                c == '(' || c == ')' || c == ',' -> {
                    out.add(Tok(c.toString(), i))
                    i++
                }
                c == '\'' || c == '"' -> {
                    val close = input.indexOf(c, i + 1)
                    if (close < 0) throw FilterParseException("unterminated string", i)
                    out.add(Tok(input.substring(i + 1, close), i, quoted = true))
                    i = close + 1
                }
                input.startsWith("!=", i) ||
                    input.startsWith("<=", i) ||
                    input.startsWith(">=", i) ||
                    input.startsWith("*=", i) ||
                    input.startsWith("^=", i) ||
                    input.startsWith("$=", i) -> {
                    out.add(Tok(input.substring(i, i + 2), i))
                    i += 2
                }
                c in "=<>~" -> {
                    out.add(Tok(c.toString(), i))
                    i++
                }
                else -> {
                    var j = i
                    while (j < input.length &&
                        !input[j].isWhitespace() &&
                        input[j] !in "(),=<>~!*^$"
                    ) {
                        j++
                    }
                    out.add(Tok(input.substring(i, j), i))
                    i = j
                }
            }
        }
        return out
    }

    private class Parser(
        private val tokens: List<Tok>,
    ) {
        private var idx = 0

        fun hasNext() = idx < tokens.size

        fun peek(): String = tokens.getOrNull(idx)?.text ?: ""

        fun position(): Int = tokens.getOrNull(idx)?.pos ?: 0

        private fun next(): Tok =
            tokens.getOrNull(idx++)
                ?: throw FilterParseException("unexpected end of filter", position())

        private fun expect(text: String) {
            val tok = next()
            if (tok.text != text) {
                throw FilterParseException("expected '$text', got '${tok.text}'", tok.pos)
            }
        }

        private fun isKeyword(word: String): Boolean = tokens.getOrNull(idx)?.let { !it.quoted && it.text.equals(word, true) } == true

        fun parseOr(): FilterExpr {
            var left = parseAnd()
            while (isKeyword("or")) {
                idx++
                left = FilterExpr.Or(left, parseAnd())
            }
            return left
        }

        fun parseAnd(): FilterExpr {
            var left = parseUnary()
            while (isKeyword("and")) {
                idx++
                left = FilterExpr.And(left, parseUnary())
            }
            return left
        }

        fun parseUnary(): FilterExpr =
            when {
                isKeyword("not") -> {
                    idx++
                    FilterExpr.Not(parseUnary())
                }
                peek() == "(" -> {
                    idx++
                    val e = parseOr()
                    expect(")")
                    e
                }
                isKeyword("exists") -> {
                    idx++
                    FilterExpr.Exists(next().text)
                }
                else -> parsePredicate()
            }

        fun parsePredicate(): FilterExpr {
            val field = next()
            if (field.quoted || field.text in listOf("(", ")", ",")) {
                throw FilterParseException("expected a field name", field.pos)
            }
            if (isKeyword("in")) {
                idx++
                expect("(")
                val values = mutableListOf<String>()
                while (true) {
                    values.add(next().text)
                    if (peek() == ",") {
                        idx++
                    } else {
                        break
                    }
                }
                expect(")")
                return FilterExpr.InList(field.text, values)
            }
            val op = next()
            if (op.text !in listOf("=", "!=", "<", "<=", ">", ">=", "~", "*=", "^=", "$=")) {
                throw FilterParseException(
                    "expected an operator after '${field.text}', got '${op.text}'",
                    op.pos,
                )
            }
            val value = next()
            return FilterExpr.Compare(field.text, op.text, value.text)
        }
    }

    /** Field names referenced by an expression (for validation/suggestions). */
    fun fields(expr: FilterExpr): Set<String> =
        when (expr) {
            is FilterExpr.Compare -> setOf(expr.field)
            is FilterExpr.InList -> setOf(expr.field)
            is FilterExpr.Exists -> setOf(expr.field)
            is FilterExpr.And -> fields(expr.left) + fields(expr.right)
            is FilterExpr.Or -> fields(expr.left) + fields(expr.right)
            is FilterExpr.Not -> fields(expr.inner)
        }
}

object FilterEvaluator {
    fun matches(
        expr: FilterExpr,
        record: JsonValue.Obj,
    ): Boolean =
        when (expr) {
            is FilterExpr.And -> matches(expr.left, record) && matches(expr.right, record)
            is FilterExpr.Or -> matches(expr.left, record) || matches(expr.right, record)
            is FilterExpr.Not -> !matches(expr.inner, record)
            is FilterExpr.Exists -> fieldValue(record, expr.field) != null
            is FilterExpr.InList -> {
                val actual = fieldValue(record, expr.field)?.display()
                actual != null && expr.values.any { equalLoose(actual, it) }
            }
            is FilterExpr.Compare -> compare(record, expr)
        }

    fun fieldValue(
        record: JsonValue.Obj,
        field: String,
    ): JsonValue? = Json.query(record, field)

    private fun equalLoose(
        a: String,
        b: String,
    ): Boolean {
        if (a.equals(b, true)) return true
        val an = a.toDoubleOrNull()
        val bn = b.toDoubleOrNull()
        return an != null && bn != null && an == bn
    }

    private fun compare(
        record: JsonValue.Obj,
        expr: FilterExpr.Compare,
    ): Boolean {
        val node = fieldValue(record, expr.field) ?: return expr.op == "!="
        val actual = node.display()
        val expected = expr.value
        val an = actual.toDoubleOrNull()
        val bn = expected.toDoubleOrNull()
        return when (expr.op) {
            "=" -> equalLoose(actual, expected)
            "!=" -> !equalLoose(actual, expected)
            "<" -> if (an != null && bn != null) an < bn else actual < expected
            "<=" -> if (an != null && bn != null) an <= bn else actual <= expected
            ">" -> if (an != null && bn != null) an > bn else actual > expected
            ">=" -> if (an != null && bn != null) an >= bn else actual >= expected
            "~" ->
                try {
                    Regex(expected).containsMatchIn(actual)
                } catch (e: Exception) {
                    false
                }
            "*=" -> actual.contains(expected, ignoreCase = true)
            "^=" -> actual.startsWith(expected, ignoreCase = true)
            "$=" -> actual.endsWith(expected, ignoreCase = true)
            else -> false
        }
    }
}

data class SortKey(
    val field: String,
    val descending: Boolean = false,
)

object Sorting {
    /** Parse `-createdAt,+name` or `name:desc,views:asc`. */
    fun parse(spec: String): List<SortKey> =
        spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
            when {
                part.startsWith("-") -> SortKey(part.substring(1), descending = true)
                part.startsWith("+") -> SortKey(part.substring(1))
                part.contains(':') -> {
                    val (field, dir) = part.split(':', limit = 2)
                    SortKey(field, dir.equals("desc", true))
                }
                else -> SortKey(part)
            }
        }

    fun comparator(keys: List<SortKey>): Comparator<JsonValue.Obj> =
        Comparator { a, b ->
            for (key in keys) {
                val av = FilterEvaluator.fieldValue(a, key.field)
                val bv = FilterEvaluator.fieldValue(b, key.field)
                val c = compareValues(av, bv)
                if (c != 0) return@Comparator if (key.descending) -c else c
            }
            0
        }

    fun compareValues(
        a: JsonValue?,
        b: JsonValue?,
    ): Int =
        when {
            a == null && b == null -> 0
            a == null -> -1 // missing sorts first ascending
            b == null -> 1
            a is JsonValue.Num && b is JsonValue.Num -> a.value.compareTo(b.value)
            a is JsonValue.Bool && b is JsonValue.Bool -> a.value.compareTo(b.value)
            else -> a.display().compareTo(b.display(), ignoreCase = true)
        }
}

data class PageRequest(
    val limit: Int = 50,
    val offset: Int = 0,
    val cursor: String? = null,
) {
    fun validate(): String? =
        when {
            limit !in 1..1000 -> "--limit must be between 1 and 1000"
            offset < 0 -> "--offset must be >= 0"
            cursor != null && offset != 0 -> "use either --cursor or --offset, not both"
            else -> null
        }
}

data class Page<T>(
    val items: List<T>,
    val total: Int,
    val limit: Int,
    val offset: Int,
    val nextCursor: String?,
)

object Pagination {
    /**
     * Cursors are opaque: base64url of `offset:sortHash`. The sort hash
     * makes a cursor from a different ordering fail loudly instead of
     * silently skipping rows.
     */
    fun encodeCursor(
        offset: Int,
        sortSpec: String,
    ): String {
        val raw = "$offset:${sortSpec.hashCode().toString(16)}"
        return java.util.Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    fun decodeCursor(
        cursor: String,
        sortSpec: String,
    ): Int? =
        try {
            val raw =
                String(
                    java.util.Base64
                        .getUrlDecoder()
                        .decode(cursor),
                    Charsets.UTF_8,
                )
            val parts = raw.split(':')
            if (parts.size != 2 || parts[1] != sortSpec.hashCode().toString(16)) {
                null
            } else {
                parts[0].toIntOrNull()?.takeIf { it >= 0 }
            }
        } catch (e: Exception) {
            null
        }

    fun <T> page(
        all: List<T>,
        request: PageRequest,
        sortSpec: String = "",
    ): Page<T> {
        val offset =
            request.cursor?.let { decodeCursor(it, sortSpec) ?: 0 }
                ?: request.offset
        val items = all.drop(offset).take(request.limit)
        val nextOffset = offset + items.size
        val next = if (nextOffset < all.size) encodeCursor(nextOffset, sortSpec) else null
        return Page(items, all.size, request.limit, offset, next)
    }
}

object Projection {
    /** Keep only [fields] (dotted paths rebuild nested objects). */
    fun project(
        record: JsonValue.Obj,
        fields: List<String>,
    ): JsonValue.Obj {
        if (fields.isEmpty()) return record
        val out = LinkedHashMap<String, JsonValue>()
        for (field in fields) {
            val value = Json.query(record, field) ?: continue
            val parts = field.split('.')
            if (parts.size == 1) {
                out[field] = value
                continue
            }
            var current = out
            for (part in parts.dropLast(1)) {
                val existing = current[part] as? JsonValue.Obj
                val next = existing?.fields ?: LinkedHashMap()
                current[part] = JsonValue.Obj(next)
                current = next
            }
            current[parts.last()] = value
        }
        return JsonValue.Obj(out)
    }
}

enum class AggregateOp { COUNT, SUM, AVG, MIN, MAX }

object Aggregation {
    data class Group(
        val key: String,
        val count: Int,
        val value: Double,
    )

    /** `groupBy` field + numeric aggregation over [field] (count ignores it). */
    fun aggregate(
        rows: List<JsonValue.Obj>,
        groupBy: String,
        op: AggregateOp,
        field: String? = null,
    ): List<Group> {
        val groups =
            rows.groupBy {
                FilterEvaluator.fieldValue(it, groupBy)?.display() ?: "(none)"
            }
        return groups.entries.sortedBy { it.key }.map { (key, members) ->
            val numbers =
                field?.let { f ->
                    members.mapNotNull {
                        (FilterEvaluator.fieldValue(it, f) as? JsonValue.Num)?.value
                    }
                }
                    ?: emptyList()
            val value =
                when (op) {
                    AggregateOp.COUNT -> members.size.toDouble()
                    AggregateOp.SUM -> numbers.sum()
                    AggregateOp.AVG -> if (numbers.isEmpty()) 0.0 else numbers.average()
                    AggregateOp.MIN -> numbers.minOrNull() ?: 0.0
                    AggregateOp.MAX -> numbers.maxOrNull() ?: 0.0
                }
            Group(key, members.size, value)
        }
    }

    fun parseOp(raw: String): AggregateOp? = AggregateOp.entries.firstOrNull { it.name.equals(raw, true) }
}

/** Full list pipeline: filter -> sort -> project -> page, in that order. */
object ListQuery {
    data class Spec(
        val filter: String? = null,
        val sort: String? = null,
        val fields: List<String> = emptyList(),
        val page: PageRequest = PageRequest(),
    )

    sealed class Outcome {
        data class Ok(
            val page: Page<JsonValue.Obj>,
        ) : Outcome()

        data class Err(
            val error: CliError,
        ) : Outcome()
    }

    fun run(
        rows: List<JsonValue.Obj>,
        spec: Spec,
        knownFields: Set<String> = emptySet(),
    ): Outcome {
        spec.page.validate()?.let {
            return Outcome.Err(CliError("invalid-page", it, exit = ExitCode.USAGE))
        }
        var filtered = rows
        if (!spec.filter.isNullOrBlank()) {
            val expr =
                try {
                    FilterParser.parse(spec.filter)
                } catch (e: FilterParseException) {
                    return Outcome.Err(
                        CliError(
                            "invalid-filter",
                            "invalid --filter: ${e.message} (position ${e.position})",
                            "example: --filter \"status=ready and views>100\"",
                            ExitCode.USAGE,
                        ),
                    )
                }
            if (knownFields.isNotEmpty()) {
                val unknown = FilterParser.fields(expr) - knownFields
                if (unknown.isNotEmpty()) {
                    val near = unknown.flatMap { TextUtil.suggest(it, knownFields) }
                    return Outcome.Err(
                        CliError(
                            "unknown-field",
                            "unknown filter field(s): ${unknown.joinToString(", ")}",
                            if (near.isNotEmpty()) {
                                "did you mean: ${near.joinToString(", ")}?"
                            } else {
                                "known fields: ${knownFields.sorted().joinToString(", ")}"
                            },
                            ExitCode.USAGE,
                        ),
                    )
                }
            }
            filtered = filtered.filter { FilterEvaluator.matches(expr, it) }
        }
        val sortKeys = spec.sort?.let { Sorting.parse(it) } ?: emptyList()
        if (knownFields.isNotEmpty()) {
            val unknownSort = sortKeys.map { it.field }.filter { it !in knownFields }
            if (unknownSort.isNotEmpty()) {
                return Outcome.Err(
                    CliError(
                        "unknown-field",
                        "unknown sort field(s): ${unknownSort.joinToString(", ")}",
                        "known fields: ${knownFields.sorted().joinToString(", ")}",
                        ExitCode.USAGE,
                    ),
                )
            }
        }
        val sorted =
            if (sortKeys.isEmpty()) {
                filtered
            } else {
                filtered.sortedWith(Sorting.comparator(sortKeys))
            }
        if (spec.page.cursor != null &&
            Pagination.decodeCursor(spec.page.cursor, spec.sort ?: "") == null
        ) {
            return Outcome.Err(
                CliError(
                    "invalid-cursor",
                    "cursor does not match this query (sort changed?)",
                    "restart pagination without --cursor",
                    ExitCode.USAGE,
                ),
            )
        }
        val page = Pagination.page(sorted, spec.page, spec.sort ?: "")
        val projected =
            if (spec.fields.isEmpty()) {
                page.items
            } else {
                page.items.map { Projection.project(it, spec.fields) }
            }
        return Outcome.Ok(
            Page(
                projected,
                page.total,
                page.limit,
                page.offset,
                page.nextCursor,
            ),
        )
    }

    fun pageToJson(page: Page<JsonValue.Obj>): JsonValue =
        jsonObj {
            "items" to JsonValue.Arr(page.items)
            "total" to page.total
            "limit" to page.limit
            "offset" to page.offset
            putIf("nextCursor", page.nextCursor)
        }
}
