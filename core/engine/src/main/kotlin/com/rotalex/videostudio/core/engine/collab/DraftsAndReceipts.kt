package com.rotalex.videostudio.core.engine.collab

/**
 * Comment drafts (autosave), typing indicators and read receipts.
 * Drafts are per user+thread (or new-thread per video); receipts track who
 * has seen which comment so "seen by" and unread counts are exact.
 */

data class CommentDraft(
    val userId: UserId,
    val videoId: VideoId,
    val threadId: ThreadId? = null,
    val anchor: Anchor? = null,
    val title: String = "",
    val body: String = "",
    val updatedAtMicros: Long,
    val version: Int = 1,
) {
    val isEmpty: Boolean get() = title.isBlank() && body.isBlank()
    val key: String get() = "${userId.value}|${threadId?.value ?: "new:${videoId.value}"}"
}

class DraftStore(
    private val ttlMicros: Long = TimeUnits.days(7),
) {
    private val drafts = LinkedHashMap<String, CommentDraft>()

    /** Autosave: empty drafts delete themselves; version increments. */
    fun save(draft: CommentDraft): CommentDraft? {
        if (draft.isEmpty) {
            drafts.remove(draft.key)
            return null
        }
        val existing = drafts[draft.key]
        val stored = draft.copy(version = (existing?.version ?: 0) + 1)
        drafts[draft.key] = stored
        return stored
    }

    fun draftFor(
        userId: UserId,
        videoId: VideoId,
        threadId: ThreadId? = null,
    ): CommentDraft? = drafts[CommentDraft(userId, videoId, threadId, updatedAtMicros = 0).key]

    fun draftsForUser(userId: UserId): List<CommentDraft> =
        drafts.values.filter { it.userId == userId }.sortedByDescending { it.updatedAtMicros }

    fun discard(
        userId: UserId,
        videoId: VideoId,
        threadId: ThreadId? = null,
    ): Boolean = drafts.remove(CommentDraft(userId, videoId, threadId, updatedAtMicros = 0).key) != null

    fun pruneExpired(nowMicros: Long): Int {
        val keys =
            drafts.values
                .filter { nowMicros - it.updatedAtMicros > ttlMicros }
                .map { it.key }
        keys.forEach { drafts.remove(it) }
        return keys.size
    }

    fun count(): Int = drafts.size
}

/** Who is typing where; entries expire after a short TTL. */
class TypingIndicators(
    private val ttlMicros: Long = TimeUnits.minutes(1) / 6,
) {
    private data class Entry(
        val userId: UserId,
        val threadId: ThreadId,
        val atMicros: Long,
    )

    private val entries = mutableListOf<Entry>()

    fun typing(
        userId: UserId,
        threadId: ThreadId,
        nowMicros: Long,
    ) {
        entries.removeAll { it.userId == userId && it.threadId == threadId }
        entries.add(Entry(userId, threadId, nowMicros))
    }

    fun stopped(
        userId: UserId,
        threadId: ThreadId,
    ) {
        entries.removeAll { it.userId == userId && it.threadId == threadId }
    }

    fun typingIn(
        threadId: ThreadId,
        nowMicros: Long,
        excluding: UserId? = null,
    ): List<UserId> =
        entries
            .filter {
                it.threadId == threadId &&
                    nowMicros - it.atMicros <= ttlMicros &&
                    it.userId != excluding
            }.map { it.userId }
            .distinct()
            .sortedBy { it.value }

    fun prune(nowMicros: Long): Int {
        val before = entries.size
        entries.removeAll { nowMicros - it.atMicros > ttlMicros }
        return before - entries.size
    }
}

/**
 * Read receipts: per user, the latest comment sequence seen per thread.
 * Comment order is (createdAt, id), matching thread display order.
 */
class ReadReceipts {
    private val seen = mutableMapOf<Pair<UserId, ThreadId>, Pair<Long, String>>()

    fun markSeen(
        userId: UserId,
        thread: CommentThread,
    ) {
        val latest =
            thread.visibleComments
                .maxWithOrNull(compareBy({ it.createdAtMicros }, { it.id.value })) ?: return
        val key = userId to thread.id
        val current = seen[key]
        val candidate = latest.createdAtMicros to latest.id.value
        if (current == null ||
            candidate.first > current.first ||
            (candidate.first == current.first && candidate.second > current.second)
        ) {
            seen[key] = candidate
        }
    }

    fun unreadCount(
        userId: UserId,
        thread: CommentThread,
    ): Int {
        val mark =
            seen[userId to thread.id] ?: return thread.visibleComments
                .count { it.authorId != userId }
        return thread.visibleComments.count { comment ->
            comment.authorId != userId &&
                (
                    comment.createdAtMicros > mark.first ||
                        (comment.createdAtMicros == mark.first && comment.id.value > mark.second)
                )
        }
    }

    fun hasUnread(
        userId: UserId,
        thread: CommentThread,
    ): Boolean = unreadCount(userId, thread) > 0

    fun threadsWithUnread(
        userId: UserId,
        threads: List<CommentThread>,
    ): List<CommentThread> =
        threads
            .filter { hasUnread(userId, it) }
            .sortedByDescending { it.lastActivityMicros }

    fun totalUnread(
        userId: UserId,
        threads: List<CommentThread>,
    ): Int = threads.sumOf { unreadCount(userId, it) }

    /** Users who have seen the thread's latest comment. */
    fun seenBy(
        thread: CommentThread,
        candidates: List<UserId>,
    ): List<UserId> =
        candidates
            .filter { unreadCount(it, thread) == 0 && it != thread.createdBy }
            .sortedBy { it.value }

    fun clear(userId: UserId) {
        seen.keys.removeAll { it.first == userId }
    }
}
