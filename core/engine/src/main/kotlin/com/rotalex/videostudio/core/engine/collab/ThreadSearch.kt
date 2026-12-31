package com.rotalex.videostudio.core.engine.collab

/**
 * Thread search/filter/sort with relevance scoring and facets. Pure
 * functions over thread lists; the store indexes narrow candidates first.
 */

enum class ThreadSort { RELEVANCE, NEWEST, OLDEST, LAST_ACTIVITY, QUEUE, ANCHOR_FRAME, PRIORITY }

data class ThreadQuery(
    val text: String = "",
    val statuses: Set<ThreadStatus> = emptySet(),
    val kinds: Set<CommentKind> = emptySet(),
    val priorities: Set<Priority> = emptySet(),
    val assigneeId: UserId? = null,
    val authorId: UserId? = null,
    val mentionedUserId: UserId? = null,
    val tagsAny: Set<String> = emptySet(),
    val tagsAll: Set<String> = emptySet(),
    val anchorOverlap: FrameRange? = null,
    val createdAfterMicros: Long? = null,
    val createdBeforeMicros: Long? = null,
    val unresolvedOnly: Boolean = false,
    val orphanedOnly: Boolean = false,
    val roundId: RoundId? = null,
    val sort: ThreadSort = ThreadSort.RELEVANCE,
    val offset: Int = 0,
    val limit: Int = 50,
) {
    init {
        require(offset >= 0) { "offset must not be negative" }
        require(limit in 1..500) { "limit outside 1..500" }
    }
}

data class SearchHit(
    val thread: CommentThread,
    val score: Int,
    val matchedTerms: List<String>,
)

data class SearchPage(
    val hits: List<SearchHit>,
    val totalMatches: Int,
    val offset: Int,
    val limit: Int,
) {
    val hasMore: Boolean get() = offset + hits.size < totalMatches
    val pageCount: Int get() = if (totalMatches == 0) 0 else (totalMatches + limit - 1) / limit
}

data class SearchFacets(
    val byStatus: Map<ThreadStatus, Int>,
    val byKind: Map<CommentKind, Int>,
    val byPriority: Map<Priority, Int>,
    val byAssignee: Map<UserId, Int>,
    val byTag: Map<String, Int>,
    val unassigned: Int,
    val orphaned: Int,
)

object ThreadSearch {
    private val stopwords =
        setOf(
            "the",
            "a",
            "an",
            "and",
            "or",
            "of",
            "to",
            "in",
            "is",
            "it",
            "el",
            "la",
            "los",
            "las",
            "un",
            "una",
            "y",
            "o",
            "de",
            "en",
            "es",
        )

    fun tokenize(text: String): List<String> =
        CommentText
            .plainText(text)
            .lowercase()
            .split(Regex("[^a-z0-9áéíóúñü]+"))
            .filter { it.length >= 2 && it !in stopwords }

    fun matches(
        thread: CommentThread,
        query: ThreadQuery,
    ): Boolean {
        if (query.statuses.isNotEmpty() && thread.status !in query.statuses) return false
        if (query.kinds.isNotEmpty() && thread.kind !in query.kinds) return false
        if (query.priorities.isNotEmpty() && thread.priority !in query.priorities) return false
        if (query.assigneeId != null && thread.assigneeId != query.assigneeId) return false
        if (query.authorId != null && thread.createdBy != query.authorId) return false
        if (query.mentionedUserId != null && query.mentionedUserId !in thread.allMentionedUsers) return false
        if (query.tagsAny.isNotEmpty() && thread.tags.intersect(query.tagsAny).isEmpty()) return false
        if (query.tagsAll.isNotEmpty() && !thread.tags.containsAll(query.tagsAll)) return false
        if (query.anchorOverlap != null) {
            val range = thread.anchor.range ?: return false
            if (!range.overlaps(query.anchorOverlap)) return false
        }
        if (query.createdAfterMicros != null && thread.createdAtMicros < query.createdAfterMicros) return false
        if (query.createdBeforeMicros != null && thread.createdAtMicros > query.createdBeforeMicros) return false
        if (query.unresolvedOnly && !thread.status.isActive) return false
        if (query.orphanedOnly && !thread.orphaned) return false
        if (query.roundId != null && thread.roundId != query.roundId) return false
        return true
    }

    /**
     * Relevance: title hits weigh most, then tags, then comment bodies.
     * Exact phrase in the title is a strong bonus. Zero means no text match
     * (only returned when the query has no text).
     */
    fun score(
        thread: CommentThread,
        terms: List<String>,
        phrase: String,
    ): Pair<Int, List<String>> {
        if (terms.isEmpty()) return 0 to emptyList()
        val titleTokens = tokenize(thread.title).toSet()
        val bodyTokens = thread.visibleComments.flatMap { tokenize(it.body) }
        val bodyCounts = bodyTokens.groupingBy { it }.eachCount()
        var score = 0
        val matched = mutableListOf<String>()
        for (term in terms.distinct()) {
            var termScore = 0
            if (term in titleTokens) termScore += 10
            if (thread.tags.any { it == term }) termScore += 6
            termScore += (bodyCounts[term] ?: 0).coerceAtMost(5) * 2
            // Prefix match helps partial words ("aud" -> "audio").
            if (termScore == 0 && titleTokens.any { it.startsWith(term) }) termScore += 4
            if (termScore > 0) {
                score += termScore
                matched.add(term)
            }
        }
        if (phrase.length >= 4 && thread.title.lowercase().contains(phrase.lowercase())) score += 25
        if (matched.size == terms.distinct().size && terms.isNotEmpty()) score += 5
        return score to matched
    }

    fun search(
        threads: List<CommentThread>,
        query: ThreadQuery,
        nowMicros: Long = 0L,
    ): SearchPage {
        val terms = tokenize(query.text)
        val filtered = threads.filter { matches(it, query) }
        val hits =
            filtered
                .map { thread ->
                    val (score, matched) = score(thread, terms, query.text.trim())
                    SearchHit(thread, score, matched)
                }.filter { terms.isEmpty() || it.score > 0 }

        val sorted =
            when (query.sort) {
                ThreadSort.RELEVANCE ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.score }
                            .thenByDescending { it.thread.lastActivityMicros }
                            .thenBy { it.thread.id.value },
                    )
                ThreadSort.NEWEST ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.thread.createdAtMicros }.thenBy { it.thread.id.value },
                    )
                ThreadSort.OLDEST ->
                    hits.sortedWith(
                        compareBy<SearchHit> { it.thread.createdAtMicros }.thenBy { it.thread.id.value },
                    )
                ThreadSort.LAST_ACTIVITY ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.thread.lastActivityMicros }.thenBy { it.thread.id.value },
                    )
                ThreadSort.QUEUE ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.thread.queueRank(nowMicros) }.thenBy { it.thread.id.value },
                    )
                ThreadSort.ANCHOR_FRAME ->
                    hits.sortedWith(
                        compareBy<SearchHit> {
                            it.thread.anchor.range
                                ?.start ?: Long.MAX_VALUE
                        }.thenBy { it.thread.id.value },
                    )
                ThreadSort.PRIORITY ->
                    hits.sortedWith(
                        compareByDescending<SearchHit> { it.thread.priority.rank }
                            .thenBy { it.thread.createdAtMicros }
                            .thenBy { it.thread.id.value },
                    )
            }
        val page = sorted.drop(query.offset).take(query.limit)
        return SearchPage(page, sorted.size, query.offset, query.limit)
    }

    fun facets(
        threads: List<CommentThread>,
        query: ThreadQuery,
    ): SearchFacets {
        val matched = threads.filter { matches(it, query) }
        return SearchFacets(
            byStatus = matched.groupingBy { it.status }.eachCount(),
            byKind = matched.groupingBy { it.kind }.eachCount(),
            byPriority = matched.groupingBy { it.priority }.eachCount(),
            byAssignee = matched.mapNotNull { it.assigneeId }.groupingBy { it }.eachCount(),
            byTag =
                matched
                    .flatMap { it.tags }
                    .groupingBy { it }
                    .eachCount()
                    .entries
                    .sortedByDescending { it.value }
                    .take(20)
                    .associate { it.key to it.value },
            unassigned = matched.count { it.assigneeId == null },
            orphaned = matched.count { it.orphaned },
        )
    }

    /** Highlight ranges of [terms] inside [text], for UI rendering. */
    fun highlightRanges(
        text: String,
        terms: List<String>,
    ): List<IntRange> {
        if (terms.isEmpty()) return emptyList()
        val lower = text.lowercase()
        val ranges = mutableListOf<IntRange>()
        for (term in terms.distinct()) {
            var from = 0
            while (true) {
                val index = lower.indexOf(term, from)
                if (index < 0) break
                ranges.add(index until index + term.length)
                from = index + term.length
            }
        }
        return ranges.sortedBy { it.first }
    }

    /** Saved views: the queues a reviewer actually opens. */
    object Views {
        fun myQueue(userId: UserId): ThreadQuery =
            ThreadQuery(
                assigneeId = userId,
                unresolvedOnly = true,
                sort = ThreadSort.QUEUE,
            )

        fun mentionsOf(userId: UserId): ThreadQuery =
            ThreadQuery(
                mentionedUserId = userId,
                unresolvedOnly = true,
                sort = ThreadSort.LAST_ACTIVITY,
            )

        fun blockers(): ThreadQuery =
            ThreadQuery(
                kinds = setOf(CommentKind.BLOCKER),
                unresolvedOnly = true,
                sort = ThreadSort.QUEUE,
            )

        fun orphaned(): ThreadQuery = ThreadQuery(orphanedOnly = true, sort = ThreadSort.OLDEST)

        fun unassigned(): ThreadQuery = ThreadQuery(unresolvedOnly = true, sort = ThreadSort.QUEUE)

        fun atFrame(
            frame: Long,
            windowFrames: Long = 0,
        ): ThreadQuery =
            ThreadQuery(
                anchorOverlap =
                    FrameRange(
                        (frame - windowFrames).coerceAtLeast(0),
                        frame + windowFrames,
                    ),
                sort = ThreadSort.ANCHOR_FRAME,
            )
    }
}
