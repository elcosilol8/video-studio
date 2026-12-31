package com.rotalex.videostudio.core.engine.collab

/**
 * Review UI model shared by web/Android/TUI hosts: keyboard shortcuts with
 * conflict detection, mention autocomplete ranking, and canned replies.
 * Pure model; hosts bind real input events to it.
 */

enum class ReviewAction {
    NEXT_THREAD,
    PREVIOUS_THREAD,
    RESOLVE_THREAD,
    REOPEN_THREAD,
    REPLY,
    NEW_THREAD,
    APPROVE,
    REQUEST_CHANGES,
    TOGGLE_PLAY,
    FRAME_BACK,
    FRAME_FORWARD,
    JUMP_TO_THREAD,
    ASSIGN_TO_ME,
    SEARCH,
    CLOSE_PANEL,
}

data class Shortcut(
    val action: ReviewAction,
    val key: String,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
) {
    init {
        require(key.isNotBlank()) { "shortcut key required" }
    }

    val chord: String get() =
        buildString {
            if (ctrl) append("Ctrl+")
            if (alt) append("Alt+")
            if (shift) append("Shift+")
            append(key.uppercase())
        }
}

class ShortcutMap(
    shortcuts: List<Shortcut>,
) {
    private val byChord: Map<String, Shortcut>
    val conflicts: List<Pair<Shortcut, Shortcut>>

    init {
        val grouped = shortcuts.groupBy { it.chord }
        byChord = grouped.mapValues { it.value.first() }
        conflicts =
            grouped.values
                .filter { it.size > 1 }
                .flatMap { group -> group.zipWithNext() }
    }

    fun actionFor(
        key: String,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
    ): ReviewAction? = byChord[Shortcut(ReviewAction.SEARCH, key, ctrl, shift, alt).chord]?.action

    fun shortcutFor(action: ReviewAction): Shortcut? = byChord.values.firstOrNull { it.action == action }

    fun withRebind(shortcut: Shortcut): ShortcutMap = ShortcutMap(byChord.values.filter { it.action != shortcut.action } + shortcut)

    companion object {
        fun defaults(): ShortcutMap =
            ShortcutMap(
                listOf(
                    Shortcut(ReviewAction.NEXT_THREAD, "j"),
                    Shortcut(ReviewAction.PREVIOUS_THREAD, "k"),
                    Shortcut(ReviewAction.RESOLVE_THREAD, "e"),
                    Shortcut(ReviewAction.REOPEN_THREAD, "e", shift = true),
                    Shortcut(ReviewAction.REPLY, "r"),
                    Shortcut(ReviewAction.NEW_THREAD, "c"),
                    Shortcut(ReviewAction.APPROVE, "a", ctrl = true),
                    Shortcut(ReviewAction.REQUEST_CHANGES, "x", ctrl = true),
                    Shortcut(ReviewAction.TOGGLE_PLAY, "space"),
                    Shortcut(ReviewAction.FRAME_BACK, "arrowleft"),
                    Shortcut(ReviewAction.FRAME_FORWARD, "arrowright"),
                    Shortcut(ReviewAction.JUMP_TO_THREAD, "enter"),
                    Shortcut(ReviewAction.ASSIGN_TO_ME, "m"),
                    Shortcut(ReviewAction.SEARCH, "f", ctrl = true),
                    Shortcut(ReviewAction.CLOSE_PANEL, "escape"),
                ),
            )
    }
}

object MentionAutocomplete {
    data class Suggestion(
        val userId: UserId,
        val displayName: String,
        val score: Int,
    )

    /**
     * Ranks mention candidates for a typed prefix: exact prefix first, then
     * recent collaborators, then alphabetical. Deterministic.
     */
    fun suggest(
        prefix: String,
        participants: List<Participant>,
        recentCollaborators: List<UserId> = emptyList(),
        limit: Int = 8,
    ): List<Suggestion> {
        val needle = prefix.lowercase().removePrefix("@")
        val recentRank =
            recentCollaborators
                .withIndex()
                .associate { it.value to it.index }
        return participants
            .map { participant ->
                val id = participant.userId.value.lowercase()
                val name = participant.displayName.lowercase()
                var score = 0
                when {
                    needle.isEmpty() -> score += 10
                    id == needle -> score += 100
                    id.startsWith(needle) -> score += 80
                    name.startsWith(needle) -> score += 70
                    name.split(" ").any { it.startsWith(needle) } -> score += 60
                    id.contains(needle) -> score += 40
                    name.contains(needle) -> score += 30
                    else -> score = -1
                }
                if (score >= 0) {
                    recentRank[participant.userId]?.let { rank ->
                        score += (20 - rank).coerceAtLeast(0)
                    }
                    if (participant.role.privilege >= Role.EDITOR.privilege) score += 5
                }
                Suggestion(participant.userId, participant.displayName, score)
            }.filter { it.score >= 0 }
            .sortedWith(
                compareByDescending<Suggestion> { it.score }
                    .thenBy { it.userId.value },
            ).take(limit)
    }

    /** The partial mention being typed at [cursor] in [body], if any. */
    fun partialMentionAt(
        body: String,
        cursor: Int,
    ): Pair<Int, String>? {
        val clamped = cursor.coerceIn(0, body.length)
        var start = clamped
        while (start > 0 &&
            (
                body[start - 1].isLetterOrDigit() ||
                    body[start - 1] in "._-"
            )
        ) {
            start--
        }
        if (start == 0 || body[start - 1] != '@') return null
        if (start >= 2 && body[start - 2].isLetterOrDigit()) return null // email
        return (start - 1) to body.substring(start, clamped)
    }

    /** Inserts a chosen mention, returning new body and cursor position. */
    fun applyMention(
        body: String,
        cursor: Int,
        userId: UserId,
    ): Pair<String, Int> {
        val partial = partialMentionAt(body, cursor) ?: return body to cursor
        val (atIndex, _) = partial
        val replacement = "@${userId.value} "
        val newBody = body.substring(0, atIndex) + replacement + body.substring(cursor)
        return newBody to atIndex + replacement.length
    }
}

data class CannedReply(
    val id: String,
    val title: String,
    val body: String,
    val kind: CommentKind? = null,
)

object CannedReplies {
    val defaults: List<CannedReply> =
        listOf(
            CannedReply("fixed", "Fixed", "Fixed in the next version, please verify."),
            CannedReply("wontfix", "Won't fix", "Keeping as is: this is intentional."),
            CannedReply("need-info", "Need info", "Can you clarify what you expected here?"),
            CannedReply("duplicate", "Duplicate", "Duplicate of an earlier thread, closing this one."),
            CannedReply("approved", "Approved", "Looks good to me."),
            CannedReply("check-audio", "Check audio", "Please check the audio levels at this point.", CommentKind.ISSUE),
        )

    fun forKind(kind: CommentKind): List<CannedReply> = defaults.filter { it.kind == null || it.kind == kind }

    fun byId(id: String): CannedReply? = defaults.firstOrNull { it.id == id }
}
