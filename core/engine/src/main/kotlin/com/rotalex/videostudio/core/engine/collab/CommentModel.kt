package com.rotalex.videostudio.core.engine.collab

/**
 * Comment threads anchored to the timeline. A thread is the unit reviewers
 * resolve; individual comments are immutable revisions inside it (edits bump
 * [Comment.version] and keep [Comment.createdAtMicros]).
 */

enum class ThreadStatus {
    OPEN,
    RESOLVED,
    REOPENED,
    ARCHIVED,
    DELETED,
    ;

    val isActive: Boolean get() = this == OPEN || this == REOPENED
    val isTerminal: Boolean get() = this == ARCHIVED || this == DELETED
}

enum class CommentKind {
    NOTE,
    QUESTION,
    SUGGESTION,
    ISSUE,
    BLOCKER,
    PRAISE,
    ;

    /** Kinds that must be resolved before a gate can pass by default. */
    val blocksApproval: Boolean get() = this == ISSUE || this == BLOCKER
}

enum class Priority(
    val rank: Int,
) {
    LOW(0),
    NORMAL(1),
    HIGH(2),
    URGENT(3),
    ;

    companion object {
        fun parse(raw: String): Priority? = entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/** An `@user` mention located inside a comment body. */
data class Mention(
    val userId: UserId,
    val offset: Int,
    val length: Int,
) {
    init {
        require(offset >= 0) { "mention offset must not be negative" }
        require(length > 0) { "mention length must be positive" }
    }

    val endExclusive: Int get() = offset + length
}

data class Attachment(
    val id: AttachmentId,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val checksumHex: String,
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(sizeBytes >= 0) { "sizeBytes must not be negative" }
        require(mimeType.contains('/')) { "mimeType must look like type/subtype" }
    }

    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isAudio: Boolean get() = mimeType.startsWith("audio/")
}

data class Reaction(
    val userId: UserId,
    val emoji: String,
    val atMicros: Long,
) {
    init {
        require(emoji.isNotBlank() && emoji.length <= 8) { "emoji must be 1..8 chars" }
    }
}

data class Comment(
    val id: CommentId,
    val threadId: ThreadId,
    val authorId: UserId,
    val body: String,
    val createdAtMicros: Long,
    val editedAtMicros: Long? = null,
    val version: Int = 1,
    val mentions: List<Mention> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val reactions: List<Reaction> = emptyList(),
    val deleted: Boolean = false,
    val parentCommentId: CommentId? = null,
) {
    init {
        require(version >= 1) { "version starts at 1" }
        require(body.length <= MAX_BODY_CHARS) { "body exceeds $MAX_BODY_CHARS chars" }
        require(editedAtMicros == null || editedAtMicros >= createdAtMicros) {
            "editedAt before createdAt"
        }
    }

    val isEdited: Boolean get() = version > 1
    val mentionedUsers: Set<UserId> get() = mentions.map { it.userId }.toSet()
    val wordCount: Int get() = if (body.isBlank()) 0 else body.trim().split(Regex("\\s+")).size

    fun reactionCounts(): Map<String, Int> = reactions.groupingBy { it.emoji }.eachCount().toSortedMap()

    fun hasReacted(
        userId: UserId,
        emoji: String,
    ): Boolean = reactions.any { it.userId == userId && it.emoji == emoji }

    /** Toggles a reaction; returns the new comment (reactions are not edits). */
    fun toggleReaction(
        userId: UserId,
        emoji: String,
        atMicros: Long,
    ): Comment =
        if (hasReacted(userId, emoji)) {
            copy(reactions = reactions.filterNot { it.userId == userId && it.emoji == emoji })
        } else {
            copy(reactions = reactions + Reaction(userId, emoji, atMicros))
        }

    companion object {
        const val MAX_BODY_CHARS = 10_000
    }
}

/** One markdown checklist line inside a comment body, e.g. `- [ ] fix audio`. */
data class ChecklistItem(
    val text: String,
    val done: Boolean,
    val lineIndex: Int,
)

object CommentText {
    private val mentionRegex = Regex("""@([A-Za-z0-9][A-Za-z0-9._-]{0,63})""")
    private val checklistRegex = Regex("""^\s*[-*]\s+\[( |x|X)]\s+(.*)$""")
    private val timecodeRegex = Regex("""\b(\d{1,2}):([0-5]\d):([0-5]\d)(?::(\d{1,2}))?\b""")

    /** Extracts mentions; `@@` escapes, emails (`a@b.com`) are not mentions. */
    fun extractMentions(body: String): List<Mention> {
        val result = mutableListOf<Mention>()
        for (match in mentionRegex.findAll(body)) {
            val start = match.range.first
            val before = if (start > 0) body[start - 1] else ' '
            if (before == '@' || before.isLetterOrDigit() || before == '.') continue
            val name = match.groupValues[1].trimEnd('.', '-')
            if (name.isEmpty()) continue
            result.add(Mention(UserId(name), start, name.length + 1))
        }
        return result
    }

    fun extractHashtags(body: String): List<String> =
        Regex("""#([A-Za-z0-9][A-Za-z0-9_-]{0,63})""")
            .findAll(body)
            .map { it.groupValues[1].lowercase() }
            .distinct()
            .toList()

    fun checklist(body: String): List<ChecklistItem> =
        body.lines().mapIndexedNotNull { index, line ->
            val match = checklistRegex.find(line) ?: return@mapIndexedNotNull null
            ChecklistItem(match.groupValues[2].trim(), match.groupValues[1] != " ", index)
        }

    /** Timecodes mentioned in text, as raw strings, in order of appearance. */
    fun timecodes(body: String): List<String> = timecodeRegex.findAll(body).map { it.value }.toList()

    fun validateBody(body: String): List<String> {
        val problems = mutableListOf<String>()
        if (body.isBlank()) problems.add("body must not be blank")
        if (body.length > Comment.MAX_BODY_CHARS) problems.add("body too long")
        if (body.count { it == '\u0000' } > 0) problems.add("body contains NUL")
        val mentions = extractMentions(body)
        if (mentions.size > 50) problems.add("too many mentions (${mentions.size} > 50)")
        return problems
    }

    /** Plain-text excerpt for notifications/digests, word-boundary aware. */
    fun excerpt(
        body: String,
        maxChars: Int = 140,
    ): String {
        require(maxChars >= 8) { "maxChars too small" }
        val flat = body.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= maxChars) return flat
        val cut = flat.lastIndexOf(' ', maxChars - 1)
        val end = if (cut > maxChars / 2) cut else maxChars - 1
        return flat.substring(0, end).trimEnd() + "…"
    }

    /** Strips simple markdown emphasis/links for search indexing. */
    fun plainText(body: String): String =
        body
            .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
            .replace(Regex("""[*_`~>#]"""), "")
            .replace(Regex("\\s+"), " ")
            .trim()
}

data class CommentThread(
    val id: ThreadId,
    val videoId: VideoId,
    val anchor: Anchor,
    val title: String,
    val kind: CommentKind = CommentKind.NOTE,
    val priority: Priority = Priority.NORMAL,
    val status: ThreadStatus = ThreadStatus.OPEN,
    val createdBy: UserId,
    val createdAtMicros: Long,
    val assigneeId: UserId? = null,
    val dueAtMicros: Long? = null,
    val tags: Set<String> = emptySet(),
    val comments: List<Comment> = emptyList(),
    val resolvedBy: UserId? = null,
    val resolvedAtMicros: Long? = null,
    val roundId: RoundId? = null,
    val orphaned: Boolean = false,
    val version: Long = 1L,
) {
    init {
        require(title.isNotBlank()) { "title must not be blank" }
        require(title.length <= 200) { "title too long" }
        require(tags.all { it.isNotBlank() && it == it.lowercase() }) { "tags must be lowercase" }
        require(comments.all { it.threadId == id }) { "comment belongs to another thread" }
        if (status == ThreadStatus.RESOLVED) {
            require(resolvedBy != null && resolvedAtMicros != null) {
                "resolved thread needs resolvedBy/resolvedAt"
            }
        }
    }

    val visibleComments: List<Comment> get() = comments.filterNot { it.deleted }
    val replyCount: Int get() = (visibleComments.size - 1).coerceAtLeast(0)
    val lastActivityMicros: Long
        get() = maxOf(createdAtMicros, comments.maxOfOrNull { it.editedAtMicros ?: it.createdAtMicros } ?: createdAtMicros)
    val participants: Set<UserId>
        get() =
            visibleComments.map { it.authorId }.toSet() + createdBy +
                listOfNotNull(assigneeId, resolvedBy)
    val allMentionedUsers: Set<UserId>
        get() = visibleComments.flatMap { it.mentionedUsers }.toSet()

    fun isOverdueAt(nowMicros: Long): Boolean = status.isActive && dueAtMicros != null && nowMicros > dueAtMicros

    fun ageMicros(nowMicros: Long): Long = (nowMicros - createdAtMicros).coerceAtLeast(0)

    fun resolutionMicros(): Long? = resolvedAtMicros?.let { it - createdAtMicros }

    fun checklistProgress(): Pair<Int, Int> {
        val items = visibleComments.flatMap { CommentText.checklist(it.body) }
        return items.count { it.done } to items.size
    }

    fun withComment(comment: Comment): CommentThread {
        require(comment.threadId == id) { "comment thread mismatch" }
        require(comments.none { it.id == comment.id }) { "duplicate comment id" }
        return copy(comments = comments + comment, version = version + 1)
    }

    fun withEditedComment(
        commentId: CommentId,
        newBody: String,
        editor: UserId,
        atMicros: Long,
    ): Outcome<CommentThread> {
        val existing =
            comments.firstOrNull { it.id == commentId }
                ?: return err(CollabError.NotFound("comment", commentId.value))
        if (existing.deleted) return err(CollabError.Validation("comment", "cannot edit deleted comment"))
        if (existing.authorId != editor) {
            return err(CollabError.Validation("comment", "only the author edits a comment body"))
        }
        val problems = CommentText.validateBody(newBody)
        if (problems.isNotEmpty()) return err(CollabError.Validation("body", problems.first()))
        val edited =
            existing.copy(
                body = newBody,
                editedAtMicros = atMicros,
                version = existing.version + 1,
                mentions = CommentText.extractMentions(newBody),
            )
        return ok(
            copy(
                comments = comments.map { if (it.id == commentId) edited else it },
                version = version + 1,
            ),
        )
    }

    fun resolve(
        by: UserId,
        atMicros: Long,
    ): Outcome<CommentThread> {
        if (!status.isActive) {
            return err(CollabError.InvalidTransition("thread", status.name, ThreadStatus.RESOLVED.name))
        }
        val (done, total) = checklistProgress()
        if (total > 0 && done < total && kind.blocksApproval) {
            return err(CollabError.Validation("checklist", "checklist incomplete: $done/$total"))
        }
        return ok(
            copy(
                status = ThreadStatus.RESOLVED,
                resolvedBy = by,
                resolvedAtMicros = atMicros,
                version = version + 1,
            ),
        )
    }

    fun reopen(): Outcome<CommentThread> {
        if (status != ThreadStatus.RESOLVED) {
            return err(CollabError.InvalidTransition("thread", status.name, ThreadStatus.REOPENED.name))
        }
        return ok(
            copy(
                status = ThreadStatus.REOPENED,
                resolvedBy = null,
                resolvedAtMicros = null,
                version = version + 1,
            ),
        )
    }

    fun archive(): Outcome<CommentThread> {
        if (status.isTerminal) {
            return err(CollabError.InvalidTransition("thread", status.name, ThreadStatus.ARCHIVED.name))
        }
        return ok(copy(status = ThreadStatus.ARCHIVED, version = version + 1))
    }

    fun assign(to: UserId?): CommentThread = copy(assigneeId = to, version = version + 1)

    fun withTag(tag: String): CommentThread {
        val normalized = tag.trim().lowercase()
        require(normalized.isNotBlank() && normalized.length <= 40) { "invalid tag" }
        return copy(tags = tags + normalized, version = version + 1)
    }

    fun withoutTag(tag: String): CommentThread = copy(tags = tags - tag.trim().lowercase(), version = version + 1)

    fun withAnchor(
        newAnchor: Anchor,
        orphanedNow: Boolean,
    ): CommentThread = copy(anchor = newAnchor, orphaned = orphanedNow, version = version + 1)

    /** True when [userId] is waiting on this thread (assignee or mentioned). */
    fun awaits(userId: UserId): Boolean = status.isActive && (assigneeId == userId || userId in allMentionedUsers)

    /** Sort key for review queues: blockers first, then overdue, then age. */
    fun queueRank(nowMicros: Long): Long {
        var rank = 0L
        if (kind == CommentKind.BLOCKER) rank += 1_000_000_000L
        if (kind == CommentKind.ISSUE) rank += 500_000_000L
        rank += priority.rank * 10_000_000L
        if (isOverdueAt(nowMicros)) rank += 100_000_000L
        rank += (ageMicros(nowMicros) / TimeUnits.MICROS_PER_HOUR).coerceAtMost(9_999_999L)
        return rank
    }
}

/** Aggregate counts over a thread collection, for dashboards and gates. */
data class ThreadStats(
    val total: Int,
    val open: Int,
    val resolved: Int,
    val reopened: Int,
    val blockersOpen: Int,
    val issuesOpen: Int,
    val orphaned: Int,
    val unassignedOpen: Int,
    val overdue: Int,
    val totalComments: Int,
) {
    val resolutionRatePermille: Int
        get() = if (total == 0) 1000 else resolved * 1000 / total

    companion object {
        fun of(
            threads: List<CommentThread>,
            nowMicros: Long,
        ): ThreadStats =
            ThreadStats(
                total = threads.count { it.status != ThreadStatus.DELETED },
                open = threads.count { it.status == ThreadStatus.OPEN },
                resolved = threads.count { it.status == ThreadStatus.RESOLVED },
                reopened = threads.count { it.status == ThreadStatus.REOPENED },
                blockersOpen = threads.count { it.status.isActive && it.kind == CommentKind.BLOCKER },
                issuesOpen = threads.count { it.status.isActive && it.kind == CommentKind.ISSUE },
                orphaned = threads.count { it.orphaned && it.status.isActive },
                unassignedOpen = threads.count { it.status.isActive && it.assigneeId == null },
                overdue = threads.count { it.isOverdueAt(nowMicros) },
                totalComments = threads.sumOf { it.visibleComments.size },
            )
    }
}
