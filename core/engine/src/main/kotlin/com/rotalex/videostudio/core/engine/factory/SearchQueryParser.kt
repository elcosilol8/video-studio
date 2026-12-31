package com.rotalex.videostudio.core.engine.factory

/**
 * Text query DSL for the catalog search box:
 *   hook tag:educacion status:READY kind:video -borrador "frase exacta"
 *   owner:usr_x after:2026-01-01 before:2026-12-31 sort:newest
 * Unknown fields are reported as warnings, never silently dropped.
 */
object SearchQueryParser {
    data class ParsedQuery(
        val query: SearchQuery,
        val excludedTerms: List<String>,
        val warnings: List<String>,
    )

    fun parse(
        raw: String,
        accountId: String,
        limit: Int = 50,
    ): ParsedQuery {
        val warnings = mutableListOf<String>()
        val freeTerms = mutableListOf<String>()
        val excluded = mutableListOf<String>()
        val kinds = mutableSetOf<String>()
        val statuses = mutableSetOf<String>()
        val tagsAll = mutableSetOf<String>()
        val tagsAny = mutableSetOf<String>()
        var owner: String? = null
        var after: Long? = null
        var before: Long? = null
        var sort = SearchSort.RELEVANCE

        for (token in tokenize(raw)) {
            when {
                token.startsWith("-") && token.length > 1 ->
                    excluded += token.removePrefix("-")
                token.startsWith("\"") && token.endsWith("\"") && token.length > 2 ->
                    freeTerms += token.trim('"')
                token.contains(':') -> {
                    val field = token.substringBefore(':').lowercase()
                    val value = token.substringAfter(':')
                    when (field) {
                        "tag" -> tagsAll += TagRules.normalize(value)
                        "tags" ->
                            value.split(',').forEach {
                                tagsAny += TagRules.normalize(it)
                            }
                        "status" -> statuses += value.uppercase()
                        "kind", "type" -> kinds += value.lowercase()
                        "owner" -> owner = value
                        "after" -> {
                            val date = FactoryTime.parseIsoDate(value)
                            if (date == null) {
                                warnings += "invalid after date: $value"
                            } else {
                                after = date.toEpochDay() * FactoryTime.SECONDS_PER_DAY
                            }
                        }
                        "before" -> {
                            val date = FactoryTime.parseIsoDate(value)
                            if (date == null) {
                                warnings += "invalid before date: $value"
                            } else {
                                before = date.toEpochDay() * FactoryTime.SECONDS_PER_DAY
                            }
                        }
                        "sort" -> {
                            sort =
                                when (value.lowercase()) {
                                    "newest", "recent" -> SearchSort.NEWEST
                                    "oldest" -> SearchSort.OLDEST
                                    "title" -> SearchSort.TITLE_ASC
                                    "popular" -> SearchSort.POPULARITY
                                    "relevance" -> SearchSort.RELEVANCE
                                    else -> {
                                        warnings += "unknown sort: $value"
                                        SearchSort.RELEVANCE
                                    }
                                }
                        }
                        else -> warnings += "unknown field: $field"
                    }
                }
                else -> freeTerms += token
            }
        }
        return ParsedQuery(
            query =
                SearchQuery(
                    text = freeTerms.joinToString(" "),
                    accountId = accountId,
                    kinds = kinds,
                    statuses = statuses,
                    tagsAll = tagsAll,
                    tagsAny = tagsAny,
                    ownerUserId = owner,
                    createdAfterEpochSec = after,
                    createdBeforeEpochSec = before,
                    sort = sort,
                    limit = limit,
                ),
            excludedTerms = excluded,
            warnings = warnings,
        )
    }

    /** Splits on whitespace keeping "quoted phrases" together. */
    fun tokenize(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (char in raw) {
            when {
                char == '"' -> {
                    inQuotes = !inQuotes
                    current.append(char)
                }
                char.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        tokens += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(char)
            }
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    /** Applies excluded terms as a post-filter over search hits. */
    fun applyExclusions(
        hits: List<SearchHit>,
        excludedTerms: List<String>,
    ): List<SearchHit> {
        if (excludedTerms.isEmpty()) return hits
        val normalized = excludedTerms.map { it.lowercase() }
        return hits.filter { hit ->
            val haystack =
                (
                    hit.document.title + " " +
                        hit.document.description + " " +
                        hit.document.tags.joinToString(" ")
                ).lowercase()
            normalized.none { it in haystack }
        }
    }
}

/** CSV / Markdown report rendering for catalog and account data. */
object FactoryReports {
    fun videosCsv(videos: List<CatalogVideo>): String =
        buildString {
            appendLine("id,title,status,kind,project_id,tags,versions,storage_bytes,created_at")
            for (video in videos.sortedBy { it.createdAtEpochSec }) {
                appendLine(
                    listOf(
                        video.id,
                        video.title,
                        video.status.name,
                        video.kind.name,
                        video.projectId,
                        video.tags.sorted().joinToString("|"),
                        video.versionCount.toString(),
                        video.storageBytes.toString(),
                        FactoryTime.formatEpochSec(video.createdAtEpochSec),
                    ).joinToString(",") { TextRules.escapeCsv(it) },
                )
            }
        }

    fun projectsMarkdown(projects: List<Project>): String =
        buildString {
            appendLine("| Project | Status | Kind | Videos | Storage |")
            appendLine("|---|---|---|---:|---:|")
            for (project in projects.sortedBy { it.name.lowercase() }) {
                appendLine(
                    "| ${TextRules.escapeMarkdown(project.name)} | ${project.status} " +
                        "| ${project.kind} | ${project.videoCount} " +
                        "| ${TextRules.humanBytes(project.storageBytes)} |",
                )
            }
        }

    fun membersCsv(
        memberships: List<Membership>,
        usersById: Map<String, UserProfile>,
    ): String =
        buildString {
            appendLine("user_id,email,name,role,status,joined_at,last_active")
            for (membership in memberships.sortedBy { it.joinedAtEpochSec }) {
                val user = usersById[membership.userId]
                appendLine(
                    listOf(
                        membership.userId,
                        user?.email ?: "",
                        user?.displayName ?: "",
                        membership.role.name,
                        membership.status.name,
                        FactoryTime.formatEpochSec(membership.joinedAtEpochSec),
                        membership.lastActiveAtEpochSec
                            ?.let { FactoryTime.formatEpochSec(it) } ?: "",
                    ).joinToString(",") { TextRules.escapeCsv(it) },
                )
            }
        }

    fun quotaMarkdown(statuses: List<QuotaStatus>): String =
        buildString {
            appendLine("| Dimension | Used | Limit | % |")
            appendLine("|---|---:|---:|---:|")
            for (status in statuses) {
                appendLine(
                    "| ${status.dimension.displayName} " +
                        "| ${status.dimension.format(status.effectiveUsed)} " +
                        "| ${if (status.unlimited) "∞" else status.dimension.format(status.limit)} " +
                        "| ${if (status.unlimited) "-" else status.percentUsed.toString()} |",
                )
            }
        }
}
