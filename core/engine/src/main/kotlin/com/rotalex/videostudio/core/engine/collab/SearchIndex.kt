package com.rotalex.videostudio.core.engine.collab

/**
 * Incremental inverted index over threads for fast text search in large
 * reviews. Complements [ThreadSearch] (which scans): the index narrows
 * candidates by term, then the same scoring ranks them.
 */
class ThreadSearchIndex {
    private val postings = mutableMapOf<String, MutableSet<ThreadId>>()
    private val termsByThread = mutableMapOf<ThreadId, Set<String>>()
    private val threadsById = mutableMapOf<ThreadId, CommentThread>()

    val size: Int get() = threadsById.size
    val termCount: Int get() = postings.size

    private fun termsOf(thread: CommentThread): Set<String> {
        val terms = mutableSetOf<String>()
        terms.addAll(ThreadSearch.tokenize(thread.title))
        terms.addAll(thread.tags)
        for (comment in thread.visibleComments) {
            terms.addAll(ThreadSearch.tokenize(comment.body))
        }
        return terms
    }

    fun index(thread: CommentThread) {
        remove(thread.id)
        val terms = termsOf(thread)
        termsByThread[thread.id] = terms
        threadsById[thread.id] = thread
        for (term in terms) postings.getOrPut(term) { mutableSetOf() }.add(thread.id)
    }

    fun indexAll(threads: List<CommentThread>) = threads.forEach { index(it) }

    fun remove(threadId: ThreadId): Boolean {
        val terms = termsByThread.remove(threadId) ?: return false
        threadsById.remove(threadId)
        for (term in terms) {
            postings[term]?.let { ids ->
                ids.remove(threadId)
                if (ids.isEmpty()) postings.remove(term)
            }
        }
        return true
    }

    /** Threads containing every query term (prefix match allowed). */
    fun candidates(queryText: String): List<CommentThread> {
        val terms = ThreadSearch.tokenize(queryText)
        if (terms.isEmpty()) return threadsById.values.toList()
        var result: Set<ThreadId>? = null
        for (term in terms.distinct()) {
            val exact = postings[term] ?: emptySet()
            val prefixed =
                postings.entries
                    .filter { it.key.startsWith(term) }
                    .flatMap { it.value }
                    .toSet()
            val matching = exact + prefixed
            result = result?.intersect(matching) ?: matching
            if (result.isEmpty()) return emptyList()
        }
        return result.orEmpty().mapNotNull { threadsById[it] }
    }

    /** Full query: index narrows, [ThreadSearch] filters and ranks. */
    fun search(
        query: ThreadQuery,
        nowMicros: Long = 0L,
    ): SearchPage {
        val pool =
            if (query.text.isBlank()) {
                threadsById.values.toList()
            } else {
                candidates(query.text)
            }
        return ThreadSearch.search(pool, query, nowMicros)
    }

    /** Most frequent terms, for tag clouds / topic hints. */
    fun topTerms(limit: Int = 20): List<Pair<String, Int>> =
        postings.entries
            .map { it.key to it.value.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .take(limit)

    /** Threads sharing the most terms with [threadId] (related feedback). */
    fun related(
        threadId: ThreadId,
        limit: Int = 5,
    ): List<Pair<CommentThread, Int>> {
        val terms = termsByThread[threadId] ?: return emptyList()
        val scores = mutableMapOf<ThreadId, Int>()
        for (term in terms) {
            for (other in postings[term].orEmpty()) {
                if (other == threadId) continue
                scores[other] = (scores[other] ?: 0) + 1
            }
        }
        return scores.entries
            .sortedWith(
                compareByDescending<Map.Entry<ThreadId, Int>> { it.value }
                    .thenBy { it.key.value },
            ).take(limit)
            .mapNotNull { entry -> threadsById[entry.key]?.let { it to entry.value } }
    }

    fun clear() {
        postings.clear()
        termsByThread.clear()
        threadsById.clear()
    }
}

/** Keyword/topic extraction over a thread set (term frequency, no ML). */
object TopicExtractor {
    data class Topic(
        val term: String,
        val threadCount: Int,
        val openCount: Int,
    )

    fun topics(
        threads: List<CommentThread>,
        limit: Int = 10,
    ): List<Topic> {
        val byTerm = mutableMapOf<String, MutableSet<ThreadId>>()
        val openByTerm = mutableMapOf<String, MutableSet<ThreadId>>()
        for (thread in threads) {
            val terms = ThreadSearch.tokenize(thread.title).toSet() + thread.tags
            for (term in terms) {
                byTerm.getOrPut(term) { mutableSetOf() }.add(thread.id)
                if (thread.status.isActive) {
                    openByTerm.getOrPut(term) { mutableSetOf() }.add(thread.id)
                }
            }
        }
        return byTerm.entries
            .map { Topic(it.key, it.value.size, openByTerm[it.key]?.size ?: 0) }
            .filter { it.threadCount >= 2 }
            .sortedWith(
                compareByDescending<Topic> { it.openCount }
                    .thenByDescending { it.threadCount }
                    .thenBy { it.term },
            ).take(limit)
    }
}
