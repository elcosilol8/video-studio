package com.rotalex.videostudio.core.engine.collab

/**
 * Content policy: deterministic rate limiting (token bucket), duplicate
 * detection, link extraction and attachment rules. Protects review threads
 * from spam and accidental double-posts without external services.
 */

/** Token bucket refilled by explicit time; no wall clock inside. */
class TokenBucket(
    val capacity: Int,
    val refillTokens: Int,
    val refillPeriodMicros: Long,
    startMicros: Long,
) {
    init {
        require(capacity > 0 && refillTokens > 0 && refillPeriodMicros > 0) {
            "bucket parameters must be positive"
        }
    }

    private var tokens: Double = capacity.toDouble()
    private var lastRefillMicros: Long = startMicros

    private fun refill(nowMicros: Long) {
        if (nowMicros <= lastRefillMicros) return
        val periods = (nowMicros - lastRefillMicros).toDouble() / refillPeriodMicros
        tokens = minOf(capacity.toDouble(), tokens + periods * refillTokens)
        lastRefillMicros = nowMicros
    }

    fun tryAcquire(
        nowMicros: Long,
        cost: Int = 1,
    ): Boolean {
        require(cost > 0) { "cost must be positive" }
        refill(nowMicros)
        if (tokens < cost) return false
        tokens -= cost
        return true
    }

    fun available(nowMicros: Long): Int {
        refill(nowMicros)
        return tokens.toInt()
    }

    /** Micros until [cost] tokens are available; 0 if already available. */
    fun waitMicros(
        nowMicros: Long,
        cost: Int = 1,
    ): Long {
        refill(nowMicros)
        if (tokens >= cost) return 0
        val missing = cost - tokens
        return (missing * refillPeriodMicros / refillTokens).toLong() + 1
    }
}

/** Per-user buckets for comment posting and reactions. */
class RateLimiter(
    private val commentCapacity: Int = 20,
    private val commentRefillPerMinute: Int = 10,
) {
    private val buckets = mutableMapOf<UserId, TokenBucket>()

    fun allowComment(
        userId: UserId,
        nowMicros: Long,
    ): Boolean {
        val bucket =
            buckets.getOrPut(userId) {
                TokenBucket(commentCapacity, commentRefillPerMinute, TimeUnits.MICROS_PER_MINUTE, nowMicros)
            }
        return bucket.tryAcquire(nowMicros)
    }

    fun waitMicros(
        userId: UserId,
        nowMicros: Long,
    ): Long = buckets[userId]?.waitMicros(nowMicros) ?: 0L

    fun reset(userId: UserId) {
        buckets.remove(userId)
    }
}

object ContentPolicy {
    private val urlRegex = Regex("""https?://[^\s<>()\[\]]+""")
    private val allowedMimePrefixes = listOf("image/", "video/", "audio/", "text/", "application/pdf")
    const val MAX_ATTACHMENT_BYTES: Long = 50L * 1024 * 1024
    const val MAX_ATTACHMENTS_PER_COMMENT: Int = 10
    const val MAX_LINKS_PER_COMMENT: Int = 10

    fun extractLinks(body: String): List<String> = urlRegex.findAll(body).map { it.value.trimEnd('.', ',', ')') }.toList()

    data class PolicyCheck(
        val allowed: Boolean,
        val problems: List<String>,
    )

    fun checkComment(
        body: String,
        attachments: List<Attachment>,
    ): PolicyCheck {
        val problems = mutableListOf<String>()
        problems.addAll(CommentText.validateBody(body))
        val links = extractLinks(body)
        if (links.size > MAX_LINKS_PER_COMMENT) {
            problems.add("too many links (${links.size} > $MAX_LINKS_PER_COMMENT)")
        }
        if (attachments.size > MAX_ATTACHMENTS_PER_COMMENT) {
            problems.add("too many attachments")
        }
        for (attachment in attachments) {
            if (allowedMimePrefixes.none { attachment.mimeType.startsWith(it) }) {
                problems.add("attachment type ${attachment.mimeType} not allowed")
            }
            if (attachment.sizeBytes > MAX_ATTACHMENT_BYTES) {
                problems.add("attachment ${attachment.fileName} exceeds size limit")
            }
            if (attachment.checksumHex.isBlank()) {
                problems.add("attachment ${attachment.fileName} missing checksum")
            }
        }
        // Shouting: long all-caps bodies read as spam in review queues.
        val letters = body.filter { it.isLetter() }
        if (letters.length >= 30 && letters.all { it.isUpperCase() }) {
            problems.add("body is all caps")
        }
        return PolicyCheck(problems.isEmpty(), problems)
    }

    /**
     * Near-duplicate detection for accidental double posts: same author,
     * same thread, normalised body equal within a time window.
     */
    fun isDuplicate(
        candidateBody: String,
        authorId: UserId,
        thread: CommentThread,
        nowMicros: Long,
        windowMicros: Long = TimeUnits.minutes(5),
    ): Boolean {
        val normalized = normalize(candidateBody)
        return thread.visibleComments.any { comment ->
            comment.authorId == authorId &&
                nowMicros - comment.createdAtMicros in 0..windowMicros &&
                normalize(comment.body) == normalized
        }
    }

    fun normalize(body: String): String =
        body
            .lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', '!')

    /** Similarity in permille via token-set Jaccard, for duplicate threads. */
    fun similarityPermille(
        a: String,
        b: String,
    ): Int {
        val tokensA = ThreadSearch.tokenize(a).toSet()
        val tokensB = ThreadSearch.tokenize(b).toSet()
        if (tokensA.isEmpty() && tokensB.isEmpty()) return 1000
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0
        val intersection = tokensA.intersect(tokensB).size
        val union = tokensA.union(tokensB).size
        return intersection * 1000 / union
    }

    /** Existing threads that look like duplicates of a proposed title. */
    fun duplicateCandidates(
        title: String,
        anchor: Anchor,
        existing: List<CommentThread>,
        thresholdPermille: Int = 600,
    ): List<Pair<CommentThread, Int>> =
        existing
            .filter { it.status.isActive }
            .map { thread ->
                var score = similarityPermille(title, thread.title)
                val a = anchor.range
                val b = thread.anchor.range
                if (a != null && b != null && a.overlaps(b)) score += 150
                thread to score.coerceAtMost(1000)
            }.filter { it.second >= thresholdPermille }
            .sortedByDescending { it.second }
}
