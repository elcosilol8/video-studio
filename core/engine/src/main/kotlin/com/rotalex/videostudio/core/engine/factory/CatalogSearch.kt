package com.rotalex.videostudio.core.engine.factory

/** One searchable catalog document (project, video, template, asset...). */
data class SearchDocument(
    val resourceKind: String,
    val resourceId: String,
    val accountId: String,
    val title: String,
    val description: String = "",
    val tags: Set<String> = emptySet(),
    val status: String = "",
    val ownerUserId: String = "",
    val createdAtEpochSec: Long = 0,
    val updatedAtEpochSec: Long = 0,
    val popularity: Long = 0,
) {
    fun fieldTokens(): Map<String, List<String>> =
        mapOf(
            "title" to TextRules.tokenize(title),
            "description" to TextRules.tokenize(description),
            "tags" to tags.flatMap { TextRules.tokenize(it) },
            "status" to listOf(status.lowercase()),
        )
}

data class SearchHit(
    val document: SearchDocument,
    val score: Double,
    val matchedFields: Set<String>,
)

enum class SearchSort { RELEVANCE, NEWEST, OLDEST, TITLE_ASC, TITLE_DESC, POPULARITY }

data class SearchQuery(
    val text: String = "",
    val accountId: String,
    val kinds: Set<String> = emptySet(),
    val statuses: Set<String> = emptySet(),
    val tagsAll: Set<String> = emptySet(),
    val tagsAny: Set<String> = emptySet(),
    val ownerUserId: String? = null,
    val createdAfterEpochSec: Long? = null,
    val createdBeforeEpochSec: Long? = null,
    val sort: SearchSort = SearchSort.RELEVANCE,
    val limit: Int = 50,
    val cursor: String? = null,
) {
    init {
        require(limit in 1..500) { "limit out of range" }
    }
}

data class SearchPage(
    val hits: List<SearchHit>,
    val totalMatches: Int,
    val nextCursor: String?,
)

/**
 * Inverted-index search over catalog documents. Field weights: title 5,
 * tags 3, description 1; prefix matches score half of exact; recent and
 * popular documents get a small deterministic boost. Cursor pagination is
 * offset-based but opaque to callers.
 */
class CatalogIndex {
    private val documents = mutableMapOf<String, SearchDocument>()
    private val inverted = mutableMapOf<String, MutableSet<String>>()

    private fun key(document: SearchDocument): String = "${document.resourceKind}:${document.resourceId}"

    fun upsert(document: SearchDocument) {
        remove(document.resourceKind, document.resourceId)
        documents[key(document)] = document
        val tokens =
            document
                .fieldTokens()
                .values
                .flatten()
                .toSet()
        for (token in tokens) {
            inverted.getOrPut(token) { mutableSetOf() } += key(document)
        }
    }

    fun remove(
        resourceKind: String,
        resourceId: String,
    ): Boolean {
        val docKey = "$resourceKind:$resourceId"
        val existing = documents.remove(docKey) ?: return false
        val tokens =
            existing
                .fieldTokens()
                .values
                .flatten()
                .toSet()
        for (token in tokens) {
            inverted[token]?.remove(docKey)
            if (inverted[token]?.isEmpty() == true) inverted.remove(token)
        }
        return true
    }

    fun size(): Int = documents.size

    fun document(
        resourceKind: String,
        resourceId: String,
    ): SearchDocument? = documents["$resourceKind:$resourceId"]

    private fun passesFilters(
        document: SearchDocument,
        query: SearchQuery,
    ): Boolean {
        if (document.accountId != query.accountId) return false
        if (query.kinds.isNotEmpty() && document.resourceKind !in query.kinds) return false
        if (query.statuses.isNotEmpty() && document.status !in query.statuses) return false
        if (query.tagsAll.isNotEmpty() && !document.tags.containsAll(query.tagsAll)) return false
        if (query.tagsAny.isNotEmpty() &&
            document.tags.intersect(query.tagsAny).isEmpty()
        ) {
            return false
        }
        if (query.ownerUserId != null && document.ownerUserId != query.ownerUserId) return false
        if (query.createdAfterEpochSec != null &&
            document.createdAtEpochSec < query.createdAfterEpochSec
        ) {
            return false
        }
        if (query.createdBeforeEpochSec != null &&
            document.createdAtEpochSec >= query.createdBeforeEpochSec
        ) {
            return false
        }
        return true
    }

    private fun score(
        document: SearchDocument,
        queryTokens: List<String>,
        nowEpochSec: Long,
    ): SearchHit? {
        if (queryTokens.isEmpty()) {
            return SearchHit(document, popularityBoost(document, nowEpochSec), emptySet())
        }
        val fields = document.fieldTokens()
        val weights = mapOf("title" to 5.0, "tags" to 3.0, "description" to 1.0, "status" to 0.5)
        var total = 0.0
        val matchedFields = mutableSetOf<String>()
        for (queryToken in queryTokens) {
            var bestForToken = 0.0
            for ((field, tokens) in fields) {
                val weight = weights[field] ?: 1.0
                val fieldScore =
                    when {
                        queryToken in tokens -> weight
                        tokens.any { it.startsWith(queryToken) } -> weight * 0.5
                        tokens.any { TextRules.similarity(it, queryToken) >= 0.85 } -> weight * 0.3
                        else -> 0.0
                    }
                if (fieldScore > 0) matchedFields += field
                bestForToken = maxOf(bestForToken, fieldScore)
            }
            if (bestForToken == 0.0) return null
            total += bestForToken
        }
        val phrase = queryTokens.joinToString(" ")
        if (queryTokens.size > 1 &&
            document.title.lowercase().contains(phrase)
        ) {
            total += 4.0
        }
        return SearchHit(
            document,
            total + popularityBoost(document, nowEpochSec),
            matchedFields,
        )
    }

    private fun popularityBoost(
        document: SearchDocument,
        nowEpochSec: Long,
    ): Double {
        val ageDays = maxOf(0L, (nowEpochSec - document.updatedAtEpochSec) / 86_400L)
        val recency = 1.0 / (1.0 + ageDays / 30.0)
        val popularity = kotlin.math.log10(1.0 + document.popularity)
        return recency * 0.5 + popularity * 0.25
    }

    fun search(
        query: SearchQuery,
        nowEpochSec: Long,
    ): SearchPage {
        val queryTokens = TextRules.tokenize(query.text)
        val candidateKeys: Set<String> =
            if (queryTokens.isEmpty()) {
                documents.keys
            } else {
                var acc: Set<String>? = null
                for (token in queryTokens) {
                    val matches = mutableSetOf<String>()
                    for ((indexedToken, docKeys) in inverted) {
                        if (indexedToken == token ||
                            indexedToken.startsWith(token) ||
                            TextRules.similarity(indexedToken, token) >= 0.85
                        ) {
                            matches += docKeys
                        }
                    }
                    acc = if (acc == null) matches else acc intersect matches
                    if (acc.isEmpty()) break
                }
                acc ?: emptySet()
            }
        val hits =
            candidateKeys
                .mapNotNull { documents[it] }
                .filter { passesFilters(it, query) }
                .mapNotNull { score(it, queryTokens, nowEpochSec) }
        val sorted =
            when (query.sort) {
                SearchSort.RELEVANCE ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.score }
                            .thenByDescending { it.document.updatedAtEpochSec },
                    )
                SearchSort.NEWEST -> hits.sortedByDescending { it.document.createdAtEpochSec }
                SearchSort.OLDEST -> hits.sortedBy { it.document.createdAtEpochSec }
                SearchSort.TITLE_ASC -> hits.sortedBy { it.document.title.lowercase() }
                SearchSort.TITLE_DESC -> hits.sortedByDescending { it.document.title.lowercase() }
                SearchSort.POPULARITY -> hits.sortedByDescending { it.document.popularity }
            }
        val offset = query.cursor?.let { decodeCursor(it) } ?: 0
        val page = sorted.drop(offset).take(query.limit)
        val nextOffset = offset + page.size
        return SearchPage(
            hits = page,
            totalMatches = sorted.size,
            nextCursor = if (nextOffset < sorted.size) encodeCursor(nextOffset) else null,
        )
    }

    private fun encodeCursor(offset: Int): String = "c_" + offset.toString(36)

    private fun decodeCursor(cursor: String): Int {
        require(cursor.startsWith("c_")) { "invalid cursor" }
        return cursor.removePrefix("c_").toIntOrNull(36)
            ?: throw IllegalArgumentException("invalid cursor")
    }

    /** Facet counts for filter sidebars, over the filtered result set. */
    fun facets(
        query: SearchQuery,
        nowEpochSec: Long,
    ): Map<String, Map<String, Int>> {
        val all =
            search(query.copy(limit = 500, cursor = null), nowEpochSec)
                .hits
                .map { it.document }
        return mapOf(
            "kind" to all.groupingBy { it.resourceKind }.eachCount(),
            "status" to all.groupingBy { it.status }.eachCount(),
            "tag" to all.flatMap { it.tags }.groupingBy { it }.eachCount(),
        )
    }

    /** Type-ahead suggestions from indexed title/tag tokens. */
    fun suggest(
        accountId: String,
        prefix: String,
        limit: Int = 8,
    ): List<String> {
        val normalized = TextRules.slugify(prefix)
        if (normalized.length < 2) return emptyList()
        val accountDocKeys =
            documents.values
                .filter { it.accountId == accountId }
                .map { key(it) }
                .toSet()
        return inverted.entries
            .filter { (token, docKeys) ->
                token.startsWith(normalized) &&
                    token != normalized &&
                    docKeys.any { it in accountDocKeys }
            }.sortedByDescending { it.value.size }
            .take(limit)
            .map { it.key }
    }
}

object CatalogDocuments {
    fun ofProject(project: Project): SearchDocument =
        SearchDocument(
            resourceKind = "project",
            resourceId = project.id,
            accountId = project.accountId,
            title = project.name,
            description = project.description,
            tags = project.tags,
            status = project.status.name,
            ownerUserId = project.ownerUserId,
            createdAtEpochSec = project.createdAtEpochSec,
            updatedAtEpochSec = project.updatedAtEpochSec,
            popularity = project.videoCount.toLong(),
        )

    fun ofVideo(video: CatalogVideo): SearchDocument =
        SearchDocument(
            resourceKind = "video",
            resourceId = video.id,
            accountId = video.accountId,
            title = video.title,
            description = video.description + " " + video.caption,
            tags = video.tags,
            status = video.status.name,
            ownerUserId = video.ownerUserId,
            createdAtEpochSec = video.createdAtEpochSec,
            updatedAtEpochSec = video.updatedAtEpochSec,
            popularity = video.viewCount,
        )

    fun ofTemplate(template: CatalogTemplate): SearchDocument =
        SearchDocument(
            resourceKind = "template",
            resourceId = template.id,
            accountId = template.accountId,
            title = template.name,
            description = template.description,
            tags = template.tags,
            status = template.status.name,
            ownerUserId = template.ownerUserId,
            createdAtEpochSec = template.createdAtEpochSec,
            updatedAtEpochSec = template.updatedAtEpochSec,
            popularity = template.useCount.toLong(),
        )

    fun ofAsset(asset: CatalogAsset): SearchDocument =
        SearchDocument(
            resourceKind = "asset",
            resourceId = asset.id,
            accountId = asset.accountId,
            title = asset.name,
            description = asset.kind.name,
            tags = asset.tags,
            status = asset.license,
            ownerUserId = "",
            createdAtEpochSec = asset.createdAtEpochSec,
            updatedAtEpochSec = asset.lastUsedAtEpochSec ?: asset.createdAtEpochSec,
            popularity = asset.useCount.toLong(),
        )
}
