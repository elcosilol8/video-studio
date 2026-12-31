package com.rotalex.videostudio.core.engine.collab

/**
 * Relations between threads: duplicates, blockers and references.
 * `BLOCKS` edges must stay acyclic; duplicate marking can auto-resolve
 * the duplicate into its canonical thread.
 */

enum class LinkKind { DUPLICATE_OF, BLOCKS, RELATES_TO, SPLIT_FROM }

data class ThreadLink(
    val fromId: ThreadId,
    val toId: ThreadId,
    val kind: LinkKind,
    val createdBy: UserId,
    val createdAtMicros: Long,
) {
    init {
        require(fromId != toId) { "thread cannot link to itself" }
    }
}

class ThreadLinkGraph {
    private val links = mutableListOf<ThreadLink>()

    fun add(link: ThreadLink): Outcome<ThreadLink> {
        if (links.any { it.fromId == link.fromId && it.toId == link.toId && it.kind == link.kind }) {
            return err(CollabError.Duplicate("thread-link", "${link.fromId}->${link.toId}"))
        }
        if (link.kind == LinkKind.BLOCKS && reaches(link.toId, link.fromId, LinkKind.BLOCKS)) {
            return err(CollabError.Validation("link", "BLOCKS cycle would form"))
        }
        if (link.kind == LinkKind.DUPLICATE_OF &&
            links.any { it.fromId == link.fromId && it.kind == LinkKind.DUPLICATE_OF }
        ) {
            return err(CollabError.Validation("link", "thread already marked duplicate"))
        }
        links.add(link)
        return ok(link)
    }

    fun remove(
        fromId: ThreadId,
        toId: ThreadId,
        kind: LinkKind,
    ): Boolean = links.removeAll { it.fromId == fromId && it.toId == toId && it.kind == kind }

    fun outgoing(
        threadId: ThreadId,
        kind: LinkKind? = null,
    ): List<ThreadLink> = links.filter { it.fromId == threadId && (kind == null || it.kind == kind) }

    fun incoming(
        threadId: ThreadId,
        kind: LinkKind? = null,
    ): List<ThreadLink> = links.filter { it.toId == threadId && (kind == null || it.kind == kind) }

    /** Reachability following edges of [kind] (cycle detection, blockers). */
    fun reaches(
        from: ThreadId,
        target: ThreadId,
        kind: LinkKind,
    ): Boolean {
        val visited = mutableSetOf<ThreadId>()
        val stack = ArrayDeque<ThreadId>()
        stack.add(from)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (current == target) return true
            if (!visited.add(current)) continue
            outgoing(current, kind).forEach { stack.add(it.toId) }
        }
        return false
    }

    /** Threads that must resolve before [threadId] can (transitive BLOCKS). */
    fun blockersOf(threadId: ThreadId): Set<ThreadId> {
        val result = mutableSetOf<ThreadId>()
        val stack = ArrayDeque<ThreadId>()
        incoming(threadId, LinkKind.BLOCKS).forEach { stack.add(it.fromId) }
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (!result.add(current)) continue
            incoming(current, LinkKind.BLOCKS).forEach { stack.add(it.fromId) }
        }
        return result
    }

    fun canonicalOf(threadId: ThreadId): ThreadId {
        var current = threadId
        val seen = mutableSetOf<ThreadId>()
        while (true) {
            val next =
                outgoing(current, LinkKind.DUPLICATE_OF).firstOrNull()?.toId
                    ?: return current
            if (!seen.add(current)) return current // defensive; add() prevents cycles via duplicate rule
            current = next
        }
    }

    fun duplicatesOf(canonicalId: ThreadId): List<ThreadId> = incoming(canonicalId, LinkKind.DUPLICATE_OF).map { it.fromId }

    fun all(): List<ThreadLink> = links.toList()

    fun clear() = links.clear()
}

/** Saved search views persisted per user, encoded with the query DSL. */
data class SavedView(
    val id: String,
    val ownerId: UserId,
    val name: String,
    val queryDsl: String,
    val shared: Boolean = false,
) {
    init {
        require(id.isNotBlank() && name.isNotBlank()) { "saved view id/name required" }
    }

    fun parsed(): ParsedQuery = QueryParser.parse(queryDsl)
}

class SavedViewStore {
    private val views = LinkedHashMap<String, SavedView>()

    fun save(view: SavedView): Outcome<SavedView> {
        val parsed = view.parsed()
        if (!parsed.isValid) {
            return err(CollabError.Validation("query", parsed.errors.first()))
        }
        views[view.id] = view
        return ok(view)
    }

    fun viewsFor(userId: UserId): List<SavedView> =
        views.values
            .filter { it.ownerId == userId || it.shared }
            .sortedBy { it.name.lowercase() }

    fun delete(
        id: String,
        requester: UserId,
    ): Boolean {
        val view = views[id] ?: return false
        if (view.ownerId != requester) return false
        views.remove(id)
        return true
    }

    fun encodeAll(): String =
        views.values.sortedBy { it.id }.joinToString("\n") { view ->
            CanonicalCodec.encode(
                mapOf(
                    "id" to view.id,
                    "owner" to view.ownerId.value,
                    "name" to view.name,
                    "query" to view.queryDsl,
                    "shared" to view.shared.toString(),
                ),
            )
        }

    fun decodeAll(text: String): Outcome<Int> {
        var count = 0
        for (line in text.lines().filter { it.isNotBlank() }) {
            val fields =
                CanonicalCodec.decode(line)
                    ?: return err(CollabError.Validation("saved-view", "bad line"))
            val view =
                SavedView(
                    id = fields["id"] ?: return err(CollabError.Validation("saved-view", "missing id")),
                    ownerId =
                        UserId(
                            fields["owner"]
                                ?: return err(CollabError.Validation("saved-view", "missing owner")),
                        ),
                    name = fields["name"] ?: "",
                    queryDsl = fields["query"] ?: "",
                    shared = fields["shared"] == "true",
                )
            val saved = save(view)
            if (saved is Outcome.Err) return saved.map { 0 }
            count++
        }
        return ok(count)
    }
}
