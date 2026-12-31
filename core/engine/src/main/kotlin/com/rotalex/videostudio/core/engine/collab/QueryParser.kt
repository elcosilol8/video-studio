package com.rotalex.videostudio.core.engine.collab

/**
 * Search query DSL for the review UI/CLI:
 * `audio tag:color status:open kind:blocker assignee:editor @client is:orphaned`
 * Unknown operators are reported, never silently treated as text.
 */

data class ParsedQuery(
    val query: ThreadQuery,
    val errors: List<String>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

object QueryParser {
    fun parse(input: String): ParsedQuery {
        val errors = mutableListOf<String>()
        val textTerms = mutableListOf<String>()
        var statuses = emptySet<ThreadStatus>()
        var kinds = emptySet<CommentKind>()
        var priorities = emptySet<Priority>()
        var assignee: UserId? = null
        var author: UserId? = null
        var mentioned: UserId? = null
        var tagsAny = emptySet<String>()
        var unresolvedOnly = false
        var orphanedOnly = false
        var sort = ThreadSort.RELEVANCE

        for (token in tokenize(input)) {
            when {
                token.startsWith("@") && token.length > 1 ->
                    mentioned = UserId(token.drop(1))
                token.startsWith("#") && token.length > 1 ->
                    tagsAny = tagsAny + token.drop(1).lowercase()
                ':' in token -> {
                    val (key, value) = token.split(":", limit = 2)
                    when (key.lowercase()) {
                        "tag" -> tagsAny = tagsAny + value.lowercase()
                        "status" -> {
                            val parsed =
                                ThreadStatus.entries
                                    .firstOrNull { it.name.equals(value, ignoreCase = true) }
                            if (parsed == null) {
                                errors.add("unknown status '$value'")
                            } else {
                                statuses = statuses + parsed
                            }
                        }
                        "kind" -> {
                            val parsed =
                                CommentKind.entries
                                    .firstOrNull { it.name.equals(value, ignoreCase = true) }
                            if (parsed == null) {
                                errors.add("unknown kind '$value'")
                            } else {
                                kinds = kinds + parsed
                            }
                        }
                        "priority" -> {
                            val parsed = Priority.parse(value)
                            if (parsed == null) {
                                errors.add("unknown priority '$value'")
                            } else {
                                priorities = priorities + parsed
                            }
                        }
                        "assignee" ->
                            assignee =
                                if (value == "none") {
                                    null
                                } else {
                                    runCatching { UserId(value) }.getOrElse {
                                        errors.add("invalid assignee '$value'")
                                        null
                                    }
                                }
                        "author" ->
                            author =
                                runCatching { UserId(value) }.getOrElse {
                                    errors.add("invalid author '$value'")
                                    null
                                }
                        "is" ->
                            when (value.lowercase()) {
                                "open", "unresolved" -> unresolvedOnly = true
                                "orphaned" -> orphanedOnly = true
                                "resolved" -> statuses = statuses + ThreadStatus.RESOLVED
                                "blocker" -> kinds = kinds + CommentKind.BLOCKER
                                else -> errors.add("unknown is: filter '$value'")
                            }
                        "sort" -> {
                            val parsed =
                                ThreadSort.entries.firstOrNull {
                                    it.name.equals(value.replace('-', '_'), ignoreCase = true)
                                }
                            if (parsed == null) {
                                errors.add("unknown sort '$value'")
                            } else {
                                sort = parsed
                            }
                        }
                        else -> errors.add("unknown operator '$key:'")
                    }
                }
                else -> textTerms.add(token)
            }
        }

        return ParsedQuery(
            ThreadQuery(
                text = textTerms.joinToString(" "),
                statuses = statuses,
                kinds = kinds,
                priorities = priorities,
                assigneeId = assignee,
                authorId = author,
                mentionedUserId = mentioned,
                tagsAny = tagsAny,
                unresolvedOnly = unresolvedOnly,
                orphanedOnly = orphanedOnly,
                sort = sort,
            ),
            errors,
        )
    }

    /** Splits on whitespace, keeping "quoted phrases" as one text term. */
    fun tokenize(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (c in input) {
            when {
                c == '"' -> inQuotes = !inQuotes
                c.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    /** Renders a query back to DSL (round-trip for saved searches). */
    fun render(query: ThreadQuery): String =
        buildList {
            if (query.text.isNotBlank()) add(query.text)
            query.statuses.sortedBy { it.name }.forEach { add("status:${it.name.lowercase()}") }
            query.kinds.sortedBy { it.name }.forEach { add("kind:${it.name.lowercase()}") }
            query.priorities.sortedBy { it.name }.forEach { add("priority:${it.name.lowercase()}") }
            query.assigneeId?.let { add("assignee:${it.value}") }
            query.authorId?.let { add("author:${it.value}") }
            query.mentionedUserId?.let { add("@${it.value}") }
            query.tagsAny.sorted().forEach { add("#$it") }
            if (query.unresolvedOnly) add("is:open")
            if (query.orphanedOnly) add("is:orphaned")
            if (query.sort != ThreadSort.RELEVANCE) {
                add("sort:${query.sort.name.lowercase().replace('_', '-')}")
            }
        }.joinToString(" ")
}
