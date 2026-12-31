package com.rotalex.videostudio.core.engine.assets2

import kotlin.math.ln
import kotlin.math.max

/**
 * Full-text search / index model over the asset catalog: tokenizer with
 * accent folding (Spanish + English stopwords), weighted-field inverted
 * index, BM25 ranking, a small query language, filters and facets.
 *
 * A real deployment would put Lucene/Meilisearch behind the same interface;
 * this in-memory index is the deterministic reference implementation and the
 * fallback for offline/desktop use (see docs/numero-104.md).
 */

object Tokenizer {
    val STOPWORDS: Set<String> =
        setOf(
            // English
            "the",
            "a",
            "an",
            "and",
            "or",
            "of",
            "to",
            "in",
            "on",
            "for",
            "with",
            "at",
            "by",
            "from",
            "is",
            "it",
            "this",
            "that",
            "as",
            "be",
            "are",
            // Spanish
            "el",
            "la",
            "los",
            "las",
            "un",
            "una",
            "unos",
            "unas",
            "de",
            "del",
            "en",
            "y",
            "o",
            "con",
            "para",
            "por",
            "al",
            "es",
            "se",
            "su",
            "que",
        )

    /**
     * Splits text into folded tokens. CamelCase and snake_case identifiers
     * are split, numbers kept, one-character tokens dropped (except digits).
     */
    fun tokenize(
        text: String,
        dropStopwords: Boolean = true,
    ): List<String> {
        val spaced = StringBuilder()
        var previous: Char? = null
        for (ch in text) {
            if (previous != null && previous.isLowerCase() && ch.isUpperCase()) {
                spaced.append(' ')
            }
            spaced.append(ch)
            previous = ch
        }
        val folded = foldAccents(spaced.toString())
        val tokens = ArrayList<String>()
        val current = StringBuilder()

        fun flush() {
            if (current.isNotEmpty()) {
                val token = current.toString()
                current.clear()
                if (token.length >= 2 || token.first().isDigit()) {
                    if (!dropStopwords || token !in STOPWORDS) tokens.add(token)
                }
            }
        }
        for (ch in folded) {
            if (ch.isLetterOrDigit()) current.append(ch) else flush()
        }
        flush()
        return tokens
    }

    /** Token multiset with counts, preserving first-seen order. */
    fun termFrequencies(text: String): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (token in tokenize(text)) counts[token] = (counts[token] ?: 0) + 1
        return counts
    }

    /** Character trigrams for fuzzy matching. */
    fun trigrams(text: String): Set<String> {
        val folded = "  " + foldAccents(text.trim()) + " "
        if (folded.length < 3) return setOf(folded)
        val result = HashSet<String>()
        for (i in 0..folded.length - 3) result.add(folded.substring(i, i + 3))
        return result
    }

    /** Jaccard similarity over trigram sets, 0..1. */
    fun trigramSimilarity(
        a: String,
        b: String,
    ): Double {
        val ta = trigrams(a)
        val tb = trigrams(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val intersection = ta.intersect(tb).size
        val union = ta.union(tb).size
        return intersection.toDouble() / union
    }

    /** Levenshtein edit distance with early exit above [maxDistance]. */
    fun editDistance(
        a: String,
        b: String,
        maxDistance: Int = Int.MAX_VALUE,
    ): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > maxDistance) return maxDistance + 1
        var previousRow = IntArray(b.length + 1) { it }
        var currentRow = IntArray(b.length + 1)
        for (i in 1..a.length) {
            currentRow[0] = i
            var rowMin = currentRow[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                currentRow[j] =
                    minOf(
                        previousRow[j] + 1,
                        currentRow[j - 1] + 1,
                        previousRow[j - 1] + cost,
                    )
                if (currentRow[j] < rowMin) rowMin = currentRow[j]
            }
            if (rowMin > maxDistance) return maxDistance + 1
            val swap = previousRow
            previousRow = currentRow
            currentRow = swap
        }
        return previousRow[b.length]
    }
}

/** Indexed fields with their BM25 weight multipliers. */
enum class IndexField(
    val weight: Double,
) {
    NAME(3.0),
    TAGS(2.5),
    DESCRIPTION(1.0),
    COLLECTION(1.5),
    METADATA(0.7),
    OWNER(0.5),
}

/** One document in the index (derived from an [AssetRecord]). */
data class IndexDocument(
    val assetId: AssetId,
    val fields: Map<IndexField, String>,
    val kind: MediaKind,
    val status: AssetStatus,
    val tags: Set<String>,
    val collectionIds: Set<CollectionId>,
    val accountId: String,
    val sizeBytes: Long,
    val durationMs: Long?,
    val createdAtMs: Long,
    val hasLicense: Boolean,
) {
    companion object {
        fun fromAsset(
            asset: AssetRecord,
            collectionNames: List<String> = emptyList(),
        ): IndexDocument =
            IndexDocument(
                assetId = asset.id,
                fields =
                    mapOf(
                        IndexField.NAME to MimeRegistry.stemOf(asset.name),
                        IndexField.TAGS to asset.tags.joinToString(" "),
                        IndexField.DESCRIPTION to asset.description,
                        IndexField.COLLECTION to collectionNames.joinToString(" "),
                        IndexField.METADATA to
                            asset.metadata.entries
                                .joinToString(" ") { "${it.key} ${it.value}" },
                        IndexField.OWNER to asset.ownerId,
                    ),
                kind = asset.kind,
                status = asset.status,
                tags = asset.tags,
                collectionIds = asset.collectionIds,
                accountId = asset.accountId,
                sizeBytes = asset.sizeBytes,
                durationMs = asset.durationMs,
                createdAtMs = asset.createdAtMs,
                hasLicense = asset.licenseId != null,
            )
    }
}

/** Parsed search query. */
data class SearchQuery(
    val terms: List<String> = emptyList(),
    val phrases: List<List<String>> = emptyList(),
    val fieldTerms: Map<IndexField, List<String>> = emptyMap(),
    val excludedTerms: List<String> = emptyList(),
    val tagFilters: Set<String> = emptySet(),
    val kindFilters: Set<MediaKind> = emptySet(),
    val accountId: String? = null,
    val onlyLicensed: Boolean = false,
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
    val limit: Int = 50,
    val offset: Int = 0,
) {
    val isEmpty: Boolean
        get() =
            terms.isEmpty() &&
                phrases.isEmpty() &&
                fieldTerms.isEmpty() &&
                tagFilters.isEmpty() &&
                kindFilters.isEmpty()
}

object QueryParser {
    /**
     * Query language:
     * - bare words: ranked terms
     * - `"quoted phrase"`: consecutive tokens in the name/description
     * - `tag:drone`, `kind:video`: hard filters
     * - `name:sunset`, `desc:beach`, `meta:camera`: field terms
     * - `-word`: exclusion
     * - `size:>10mb`, `size:<1gb`: size filters
     */
    fun parse(raw: String): SearchQuery {
        val terms = ArrayList<String>()
        val phrases = ArrayList<List<String>>()
        val fieldTerms = HashMap<IndexField, MutableList<String>>()
        val excluded = ArrayList<String>()
        val tagFilters = LinkedHashSet<String>()
        val kindFilters = LinkedHashSet<MediaKind>()
        var minSize: Long? = null
        var maxSize: Long? = null

        var i = 0
        val text = raw.trim()
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            if (text[i] == '"') {
                val end = text.indexOf('"', i + 1)
                val phraseText = if (end < 0) text.substring(i + 1) else text.substring(i + 1, end)
                val tokens = Tokenizer.tokenize(phraseText, dropStopwords = false)
                if (tokens.isNotEmpty()) phrases.add(tokens)
                i = if (end < 0) text.length else end + 1
                continue
            }
            var end = i
            while (end < text.length && !text[end].isWhitespace()) end++
            val word = text.substring(i, end)
            i = end
            when {
                word.startsWith("-") && word.length > 1 -> {
                    excluded.addAll(Tokenizer.tokenize(word.substring(1)))
                }
                word.contains(':') -> {
                    val key = word.substringBefore(':').lowercase()
                    val value = word.substringAfter(':')
                    when (key) {
                        "tag" -> normalizeTag(value)?.let { tagFilters.add(it) }
                        "kind" ->
                            runCatching { MediaKind.valueOf(value.uppercase()) }
                                .getOrNull()
                                ?.let { kindFilters.add(it) }
                        "name" -> addFieldTerm(fieldTerms, IndexField.NAME, value)
                        "desc", "description" ->
                            addFieldTerm(fieldTerms, IndexField.DESCRIPTION, value)
                        "meta", "metadata" ->
                            addFieldTerm(fieldTerms, IndexField.METADATA, value)
                        "collection" ->
                            addFieldTerm(fieldTerms, IndexField.COLLECTION, value)
                        "size" -> {
                            val parsed = parseSizeFilter(value)
                            if (parsed != null) {
                                if (parsed.first) {
                                    minSize = parsed.second
                                } else {
                                    maxSize = parsed.second
                                }
                            }
                        }
                        else -> terms.addAll(Tokenizer.tokenize(word))
                    }
                }
                else -> terms.addAll(Tokenizer.tokenize(word))
            }
        }
        return SearchQuery(
            terms = terms,
            phrases = phrases,
            fieldTerms = fieldTerms.mapValues { it.value.toList() },
            excludedTerms = excluded,
            tagFilters = tagFilters,
            kindFilters = kindFilters,
            minSizeBytes = minSize,
            maxSizeBytes = maxSize,
        )
    }

    private fun addFieldTerm(
        fieldTerms: MutableMap<IndexField, MutableList<String>>,
        field: IndexField,
        value: String,
    ) {
        val tokens = Tokenizer.tokenize(value)
        if (tokens.isNotEmpty()) {
            fieldTerms.getOrPut(field) { ArrayList() }.addAll(tokens)
        }
    }

    /** Returns (isMinimum, bytes) for `>10mb` / `<1gb` / `>=...` forms. */
    fun parseSizeFilter(value: String): Pair<Boolean, Long>? {
        val trimmed = value.trim()
        val (isMin, rest) =
            when {
                trimmed.startsWith(">=") -> true to trimmed.substring(2)
                trimmed.startsWith(">") -> true to trimmed.substring(1)
                trimmed.startsWith("<=") -> false to trimmed.substring(2)
                trimmed.startsWith("<") -> false to trimmed.substring(1)
                else -> return null
            }
        val size = ByteSize.parse(rest) ?: return null
        return isMin to size.bytes
    }
}

/** One ranked search hit with an explanation of the score. */
data class SearchHit(
    val assetId: AssetId,
    val score: Double,
    val matchedTerms: List<String>,
    val matchedFields: Set<IndexField>,
)

/** Facet counts computed over the full matched set (before paging). */
data class SearchFacets(
    val byKind: Map<MediaKind, Int>,
    val byStatus: Map<AssetStatus, Int>,
    val topTags: List<Pair<String, Int>>,
    val licensedCount: Int,
    val unlicensedCount: Int,
)

data class SearchResults(
    val hits: List<SearchHit>,
    val totalMatches: Int,
    val facets: SearchFacets,
    val suggestions: List<String> = emptyList(),
)

/**
 * Inverted index with BM25 ranking over weighted fields.
 * Deterministic: ties break by asset id.
 */
class AssetSearchIndex(
    private val k1: Double = 1.2,
    private val b: Double = 0.75,
) {
    private val documents = LinkedHashMap<AssetId, IndexDocument>()

    // term -> assetId -> field -> frequency
    private val postings = HashMap<String, HashMap<AssetId, HashMap<IndexField, Int>>>()
    private val docLengths = HashMap<AssetId, Double>()
    private val docTokens = HashMap<AssetId, Map<IndexField, List<String>>>()
    private var totalDocLength = 0.0

    val documentCount: Int get() = documents.size
    val termCount: Int get() = postings.size

    fun add(document: IndexDocument) {
        if (documents.containsKey(document.assetId)) remove(document.assetId)
        documents[document.assetId] = document
        val tokensByField = HashMap<IndexField, List<String>>()
        var weightedLength = 0.0
        for ((field, text) in document.fields) {
            val tokens = Tokenizer.tokenize(text)
            tokensByField[field] = tokens
            weightedLength += tokens.size * field.weight
            val frequencies = HashMap<String, Int>()
            for (token in tokens) frequencies[token] = (frequencies[token] ?: 0) + 1
            for ((term, frequency) in frequencies) {
                val byDoc = postings.getOrPut(term) { HashMap() }
                val byField = byDoc.getOrPut(document.assetId) { HashMap() }
                byField[field] = frequency
            }
        }
        docTokens[document.assetId] = tokensByField
        docLengths[document.assetId] = weightedLength
        totalDocLength += weightedLength
    }

    fun addAsset(
        asset: AssetRecord,
        collectionNames: List<String> = emptyList(),
    ) {
        add(IndexDocument.fromAsset(asset, collectionNames))
    }

    fun remove(assetId: AssetId): Boolean {
        val document = documents.remove(assetId) ?: return false
        totalDocLength -= docLengths.remove(assetId) ?: 0.0
        val tokensByField = docTokens.remove(assetId) ?: emptyMap()
        val terms = tokensByField.values.flatten().toSet()
        for (term in terms) {
            val byDoc = postings[term] ?: continue
            byDoc.remove(assetId)
            if (byDoc.isEmpty()) postings.remove(term)
        }
        return true
    }

    fun clear() {
        documents.clear()
        postings.clear()
        docLengths.clear()
        docTokens.clear()
        totalDocLength = 0.0
    }

    fun rebuild(
        assets: List<AssetRecord>,
        collectionNames: (AssetRecord) -> List<String> = { emptyList() },
    ) {
        clear()
        for (asset in assets) addAsset(asset, collectionNames(asset))
    }

    private fun averageDocLength(): Double = if (documents.isEmpty()) 1.0 else max(1.0, totalDocLength / documents.size)

    private fun idf(term: String): Double {
        val documentFrequency = postings[term]?.size ?: 0
        val n = documents.size
        if (documentFrequency == 0 || n == 0) return 0.0
        return ln(1.0 + (n - documentFrequency + 0.5) / (documentFrequency + 0.5))
    }

    private fun passesFilters(
        document: IndexDocument,
        query: SearchQuery,
    ): Boolean {
        if (query.accountId != null && document.accountId != query.accountId) return false
        if (query.kindFilters.isNotEmpty() && document.kind !in query.kindFilters) return false
        if (!document.tags.containsAll(query.tagFilters)) return false
        if (query.onlyLicensed && !document.hasLicense) return false
        if (query.minSizeBytes != null && document.sizeBytes < query.minSizeBytes) return false
        if (query.maxSizeBytes != null && document.sizeBytes > query.maxSizeBytes) return false
        for (excluded in query.excludedTerms) {
            if (postings[excluded]?.containsKey(document.assetId) == true) return false
        }
        return true
    }

    private fun containsPhrase(
        assetId: AssetId,
        phrase: List<String>,
    ): Boolean {
        val tokensByField = docTokens[assetId] ?: return false
        for ((field, tokens) in tokensByField) {
            if (field != IndexField.NAME && field != IndexField.DESCRIPTION) continue
            if (tokens.size < phrase.size) continue
            for (start in 0..tokens.size - phrase.size) {
                var matches = true
                for (offset in phrase.indices) {
                    if (tokens[start + offset] != phrase[offset]) {
                        matches = false
                        break
                    }
                }
                if (matches) return true
            }
        }
        return false
    }

    fun search(query: SearchQuery): SearchResults {
        val scores = HashMap<AssetId, Double>()
        val matchedTerms = HashMap<AssetId, MutableSet<String>>()
        val matchedFields = HashMap<AssetId, MutableSet<IndexField>>()
        val averageLength = averageDocLength()

        fun accumulate(
            term: String,
            onlyField: IndexField?,
        ) {
            val byDoc = postings[term] ?: return
            val termIdf = idf(term)
            for ((assetId, byField) in byDoc) {
                var weightedFrequency = 0.0
                for ((field, frequency) in byField) {
                    if (onlyField != null && field != onlyField) continue
                    weightedFrequency += frequency * field.weight
                    matchedFields.getOrPut(assetId) { HashSet() }.add(field)
                }
                if (weightedFrequency <= 0.0) continue
                val docLength = docLengths[assetId] ?: averageLength
                val denominator =
                    weightedFrequency +
                        k1 * (1 - b + b * docLength / averageLength)
                val contribution = termIdf * weightedFrequency * (k1 + 1) / denominator
                scores[assetId] = (scores[assetId] ?: 0.0) + contribution
                matchedTerms.getOrPut(assetId) { LinkedHashSet() }.add(term)
            }
        }

        for (term in query.terms) accumulate(term, null)
        for ((field, terms) in query.fieldTerms) {
            for (term in terms) accumulate(term, field)
        }
        for (phrase in query.phrases) {
            for (term in phrase) accumulate(term, null)
        }

        val hasTextQuery =
            query.terms.isNotEmpty() ||
                query.fieldTerms.isNotEmpty() ||
                query.phrases.isNotEmpty()
        val candidateIds: Set<AssetId> = if (hasTextQuery) scores.keys else documents.keys

        val hits = ArrayList<SearchHit>()
        for (assetId in candidateIds) {
            val document = documents[assetId] ?: continue
            if (!passesFilters(document, query)) continue
            var phraseOk = true
            for (phrase in query.phrases) {
                if (!containsPhrase(assetId, phrase)) {
                    phraseOk = false
                    break
                }
            }
            if (!phraseOk) continue
            var score = scores[assetId] ?: 0.0
            if (query.phrases.isNotEmpty()) score += query.phrases.size * 2.0
            hits.add(
                SearchHit(
                    assetId = assetId,
                    score = score,
                    matchedTerms = matchedTerms[assetId]?.toList() ?: emptyList(),
                    matchedFields = matchedFields[assetId] ?: emptySet(),
                ),
            )
        }
        hits.sortWith(compareByDescending<SearchHit> { it.score }.thenBy { it.assetId.value })

        val facets = computeFacets(hits.mapNotNull { documents[it.assetId] })
        val page = hits.drop(query.offset).take(query.limit)
        val suggestions = if (hits.isEmpty()) suggest(query.terms) else emptyList()
        return SearchResults(page, hits.size, facets, suggestions)
    }

    fun search(
        rawQuery: String,
        limit: Int = 50,
        accountId: String? = null,
    ): SearchResults = search(QueryParser.parse(rawQuery).copy(limit = limit, accountId = accountId))

    private fun computeFacets(documents: List<IndexDocument>): SearchFacets {
        val tagCounts = HashMap<String, Int>()
        for (document in documents) {
            for (tag in document.tags) tagCounts[tag] = (tagCounts[tag] ?: 0) + 1
        }
        return SearchFacets(
            byKind = documents.groupingBy { it.kind }.eachCount(),
            byStatus = documents.groupingBy { it.status }.eachCount(),
            topTags =
                tagCounts.entries
                    .map { it.key to it.value }
                    .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
                    .take(20),
            licensedCount = documents.count { it.hasLicense },
            unlicensedCount = documents.count { !it.hasLicense },
        )
    }

    /** Prefix completion over indexed terms, most frequent first. */
    fun complete(
        prefix: String,
        limit: Int = 10,
    ): List<String> {
        val folded = foldAccents(prefix.trim())
        if (folded.isEmpty()) return emptyList()
        return postings.entries
            .filter { it.key.startsWith(folded) }
            .sortedWith(
                compareByDescending<Map.Entry<String, HashMap<AssetId, HashMap<IndexField, Int>>>> {
                    it.value.size
                }.thenBy { it.key },
            ).take(limit)
            .map { it.key }
    }

    /** "Did you mean" suggestions for terms with no postings. */
    fun suggest(
        terms: List<String>,
        limit: Int = 5,
    ): List<String> {
        val suggestions = LinkedHashSet<String>()
        for (term in terms) {
            if (postings.containsKey(term)) continue
            val maxDistance = if (term.length <= 4) 1 else 2
            val candidates =
                postings.keys
                    .map { candidate -> candidate to Tokenizer.editDistance(term, candidate, maxDistance) }
                    .filter { it.second <= maxDistance }
                    .sortedWith(compareBy({ it.second }, { it.first }))
            for ((candidate, _) in candidates.take(3)) suggestions.add(candidate)
            if (suggestions.size >= limit) break
        }
        return suggestions.take(limit)
    }

    /** Most common terms in the index (for tag clouds / diagnostics). */
    fun topTerms(limit: Int = 20): List<Pair<String, Int>> =
        postings.entries
            .map { it.key to it.value.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .take(limit)

    /** Related assets: shared rare terms with the given asset. */
    fun related(
        assetId: AssetId,
        limit: Int = 10,
    ): List<SearchHit> {
        val tokens = docTokens[assetId]?.values?.flatten()?.toSet() ?: return emptyList()
        val rareTerms =
            tokens
                .filter { (postings[it]?.size ?: 0) in 2..50 }
                .sortedBy { postings[it]?.size ?: 0 }
                .take(12)
        if (rareTerms.isEmpty()) return emptyList()
        val results = search(SearchQuery(terms = rareTerms, limit = limit + 1))
        return results.hits.filter { it.assetId != assetId }.take(limit)
    }
}
