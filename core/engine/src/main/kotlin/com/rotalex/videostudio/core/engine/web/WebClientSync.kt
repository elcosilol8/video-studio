package com.rotalex.videostudio.core.engine.web

import kotlin.math.max
import kotlin.math.min

/** Web client behaviour models (#91): API client retry/cache policy, autosave,
 *  offline queue, optimistic updates with rollback, presence, command palette.
 *  Transport is injected; every policy decision is pure and tested. */

data class ClientRequest(
    val method: HttpMethod,
    val path: String,
    val bodyJson: String? = null,
    val idempotencyKey: String? = null,
)

data class ClientResponse(
    val status: Int,
    val bodyJson: String,
    val etag: String? = null,
    val retryAfterSeconds: Long? = null,
)

fun interface Transport {
    fun send(request: ClientRequest): ClientResponse
}

class RetryPolicy(
    val maxAttempts: Int = 4,
    val baseDelayMs: Long = 400,
    val maxDelayMs: Long = 8000,
) {
    fun shouldRetry(
        method: HttpMethod,
        status: Int?,
        attempt: Int,
        hasIdempotencyKey: Boolean,
    ): Boolean {
        if (attempt + 1 >= maxAttempts) return false
        val retryableStatus = status == null || status == 408 || status == 429 || status >= 500
        if (!retryableStatus) return false
        return method.idempotent || hasIdempotencyKey
    }

    fun delayMs(
        attempt: Int,
        retryAfterSeconds: Long?,
        rng: SeededRandom,
    ): Long {
        retryAfterSeconds?.let { return min(maxDelayMs * 4, it * 1000) }
        val exp = min(maxDelayMs, baseDelayMs shl min(attempt, 5))
        val jitter = (exp * 0.25 * (rng.nextInt(1000) / 1000.0)).toLong()
        return exp + jitter
    }
}

class ApiClient(
    val transport: Transport,
    val retry: RetryPolicy = RetryPolicy(),
    val rng: SeededRandom = SeededRandom(1),
) {
    data class Result(
        val response: ClientResponse,
        val attempts: Int,
        val delaysMs: List<Long>,
    )

    /** Executes with retries; delays are returned, not slept, so tests stay instant
     *  and the shell decides how to schedule. */
    fun execute(request: ClientRequest): Result {
        val delays = mutableListOf<Long>()
        var attempt = 0
        while (true) {
            val response =
                try {
                    transport.send(request)
                } catch (e: Exception) {
                    ClientResponse(0, "")
                }
            val status = if (response.status == 0) null else response.status
            if (!retry.shouldRetry(
                    request.method,
                    status,
                    attempt,
                    request.idempotencyKey != null,
                )
            ) {
                return Result(response, attempt + 1, delays)
            }
            delays += retry.delayMs(attempt, response.retryAfterSeconds, rng)
            attempt++
        }
    }

    fun problemOf(response: ClientResponse): JsonObject? =
        JsonParser
            .parseOrNull(response.bodyJson)
            ?.asObject()
            ?.takeIf { it.string("code") != null }
}

/** GET cache with ETag revalidation and stale-while-revalidate window. */
class ResponseCache(
    val maxEntries: Int = 200,
    val staleWhileRevalidateMs: Long = 60_000,
) {
    data class Entry(
        val bodyJson: String,
        val etag: String?,
        val storedAtMs: Long,
        val maxAgeMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()

    enum class Decision { FRESH, STALE_REVALIDATE, MISS }

    fun lookup(
        path: String,
        nowMs: Long,
    ): Pair<Decision, Entry?> {
        val entry = entries[path] ?: return Decision.MISS to null
        val age = nowMs - entry.storedAtMs
        return when {
            age <= entry.maxAgeMs -> Decision.FRESH to entry
            age <= entry.maxAgeMs + staleWhileRevalidateMs -> Decision.STALE_REVALIDATE to entry
            else -> Decision.MISS to entry // keep for If-None-Match
        }
    }

    fun store(
        path: String,
        response: ClientResponse,
        nowMs: Long,
        maxAgeMs: Long = 30_000,
    ) {
        if (entries.size >= maxEntries && path !in entries) {
            entries.remove(entries.keys.first())
        }
        entries[path] = Entry(response.bodyJson, response.etag, nowMs, maxAgeMs)
    }

    fun invalidate(prefix: String): Int {
        val keys = entries.keys.filter { it.startsWith(prefix) }
        keys.forEach { entries.remove(it) }
        return keys.size
    }

    fun size() = entries.size
}

/** Autosave: debounce edits, flush on interval/idle, never two saves in flight. */
class AutosavePolicy(
    val debounceMs: Long = 1500,
    val maxWaitMs: Long = 10_000,
) {
    private var dirtySinceMs: Long? = null
    private var lastEditMs: Long = 0
    private var saving: Boolean = false

    fun edited(nowMs: Long) {
        if (dirtySinceMs == null) dirtySinceMs = nowMs
        lastEditMs = nowMs
    }

    fun shouldSave(nowMs: Long): Boolean {
        val since = dirtySinceMs ?: return false
        if (saving) return false
        return nowMs - lastEditMs >= debounceMs || nowMs - since >= maxWaitMs
    }

    fun saveStarted() {
        saving = true
    }

    fun saveSucceeded(nowMs: Long) {
        saving = false
        if (lastEditMs <= nowMs - debounceMs) {
            dirtySinceMs = null
        } else {
            dirtySinceMs = lastEditMs
        }
    }

    fun saveFailed() {
        saving = false
    }

    fun isDirty() = dirtySinceMs != null

    fun nextSaveAtMs(): Long? {
        val since = dirtySinceMs ?: return null
        return min(lastEditMs + debounceMs, since + maxWaitMs)
    }
}

data class QueuedMutation(
    val id: String,
    val request: ClientRequest,
    val enqueuedAtMs: Long,
    var attempts: Int = 0,
    val coalesceKey: String? = null,
)

/** Offline mutation queue: FIFO, coalesces document saves, drops poison entries. */
class OfflineQueue(
    val maxSize: Int = 500,
    val maxAttempts: Int = 8,
) {
    private val queue = ArrayDeque<QueuedMutation>()

    fun enqueue(mutation: QueuedMutation): Boolean {
        if (mutation.coalesceKey != null) {
            val existing = queue.indexOfFirst { it.coalesceKey == mutation.coalesceKey }
            if (existing >= 0) {
                queue[existing] = mutation
                return true
            }
        }
        if (queue.size >= maxSize) return false
        queue.addLast(mutation)
        return true
    }

    fun peek(): QueuedMutation? = queue.firstOrNull()

    fun ack(id: String): Boolean {
        val idx = queue.indexOfFirst { it.id == id }
        if (idx < 0) return false
        queue.removeAt(idx)
        return true
    }

    /** Returns true when the entry should be dropped as poison. */
    fun failed(
        id: String,
        status: Int,
    ): Boolean {
        val entry = queue.firstOrNull { it.id == id } ?: return true
        entry.attempts++
        val poison = status in 400..499 && status != 408 && status != 429
        if (poison || entry.attempts >= maxAttempts) {
            ack(id)
            return true
        }
        return false
    }

    fun size() = queue.size

    fun snapshot(): List<QueuedMutation> = queue.toList()
}

/** Optimistic document edits: apply locally, confirm or roll back on response. */
class OptimisticDocument<T>(
    initial: T,
    initialVersion: Long,
) {
    var current: T = initial
        private set
    var confirmed: T = initial
        private set
    var confirmedVersion: Long = initialVersion
        private set
    private var pending: T? = null

    fun applyLocal(next: T) {
        pending = next
        current = next
    }

    fun confirm(version: Long) {
        confirmed = pending ?: current
        confirmedVersion = version
        pending = null
        current = confirmed
    }

    fun rollback(): T {
        pending = null
        current = confirmed
        return current
    }

    val hasPending get() = pending != null

    /** Server moved under us: rebase local pending onto the new confirmed base
     *  via the caller's merge; returns false when there was nothing pending. */
    fun rebase(
        serverValue: T,
        serverVersion: Long,
        merge: (base: T, local: T) -> T,
    ): Boolean {
        val local =
            pending ?: run {
                confirmed = serverValue
                confirmedVersion = serverVersion
                current = serverValue
                return false
            }
        confirmed = serverValue
        confirmedVersion = serverVersion
        val merged = merge(serverValue, local)
        pending = merged
        current = merged
        return true
    }
}

data class PresenceUser(
    val userId: String,
    val displayName: String,
    val color: String,
    val playheadFrame: Long?,
    val selectedClipIds: Set<String>,
    val lastSeenMs: Long,
    val editingClipId: String? = null,
)

class PresenceTracker(
    val staleAfterMs: Long = 15_000,
) {
    private val users = LinkedHashMap<String, PresenceUser>()

    fun update(user: PresenceUser) {
        users[user.userId] = user
    }

    fun remove(userId: String) {
        users.remove(userId)
    }

    fun active(
        nowMs: Long,
        excludeUserId: String? = null,
    ): List<PresenceUser> =
        users.values
            .filter { nowMs - it.lastSeenMs <= staleAfterMs && it.userId != excludeUserId }
            .sortedBy { it.displayName }

    fun editorsOf(
        clipId: String,
        nowMs: Long,
    ): List<PresenceUser> = active(nowMs).filter { it.editingClipId == clipId }

    fun prune(nowMs: Long): Int {
        val before = users.size
        users.entries.removeAll { nowMs - it.value.lastSeenMs > staleAfterMs }
        return before - users.size
    }

    companion object {
        private val COLORS =
            listOf(
                "#FFC300",
                "#4CC9F0",
                "#3DDC84",
                "#FF5C8A",
                "#B388FF",
                "#FF8A65",
                "#4DB6AC",
                "#F06292",
            )

        fun colorFor(userId: String): String = COLORS[(userId.hashCode().mod(COLORS.size))]
    }
}

data class PaletteCommand(
    val id: String,
    val titleEs: String,
    val titleEn: String,
    val category: String,
    val shortcutId: String? = null,
    val keywords: List<String> = emptyList(),
) {
    fun title(locale: String) = if (locale.startsWith("es")) titleEs else titleEn
}

object CommandPalette {
    /** Fuzzy subsequence scoring: consecutive and word-start matches rank higher. */
    fun score(
        query: String,
        text: String,
    ): Int? {
        val q = query.lowercase()
        val t = text.lowercase()
        if (q.isEmpty()) return 0
        var qi = 0
        var score = 0
        var lastMatch = -2
        for (i in t.indices) {
            if (qi < q.length && t[i] == q[qi]) {
                score +=
                    when {
                        i == lastMatch + 1 -> 5
                        i == 0 || t[i - 1] in " -_/" -> 4
                        else -> 1
                    }
                lastMatch = i
                qi++
            }
        }
        return if (qi == q.length) score - (t.length - q.length) / 8 else null
    }

    fun search(
        commands: List<PaletteCommand>,
        query: String,
        locale: String = "es",
        recentIds: List<String> = emptyList(),
        limit: Int = 12,
    ): List<PaletteCommand> {
        if (query.isBlank()) {
            val recent = recentIds.mapNotNull { id -> commands.firstOrNull { it.id == id } }
            return (recent + commands.filter { it !in recent }).take(limit)
        }
        return commands
            .mapNotNull { command ->
                val best =
                    listOf(command.title(locale), command.titleEn, command.category)
                        .plus(command.keywords)
                        .mapNotNull { score(query, it) }
                        .maxOrNull()
                best?.let { command to it }
            }.sortedWith(
                compareByDescending<Pair<PaletteCommand, Int>> { it.second }
                    .thenBy { it.first.title(locale) },
            ).take(limit)
            .map { it.first }
    }

    fun fromShortcuts(keymap: Keymap = Keymap()): List<PaletteCommand> =
        ShortcutCatalog.ALL.map { def ->
            PaletteCommand(
                def.id,
                def.labelEs,
                def.labelEn,
                def.category,
                def.id,
                listOf(def.category, keymap.chordFor(def.id)?.serialize() ?: ""),
            )
        }
}

data class FormFieldState(
    val name: String,
    val value: String = "",
    val touched: Boolean = false,
    val error: String? = null,
    val dirty: Boolean = false,
)

class FormState(
    val fields: Map<String, FormFieldState>,
    val validators: Map<String, (String) -> String?> = emptyMap(),
) {
    fun set(
        name: String,
        value: String,
    ): FormState {
        val field = fields[name] ?: FormFieldState(name)
        val error = if (field.touched) validators[name]?.invoke(value) else field.error
        return FormState(
            fields + (
                name to
                    field.copy(
                        value = value,
                        dirty = true,
                        error = error,
                    )
            ),
            validators,
        )
    }

    fun blur(name: String): FormState {
        val field = fields[name] ?: return this
        return FormState(
            fields + (
                name to
                    field.copy(
                        touched = true,
                        error = validators[name]?.invoke(field.value),
                    )
            ),
            validators,
        )
    }

    fun validateAll(): FormState =
        FormState(
            fields.mapValues { (name, field) ->
                field.copy(touched = true, error = validators[name]?.invoke(field.value))
            },
            validators,
        )

    val isValid get() =
        fields.values.all { it.error == null } &&
            validators.all { (name, validate) -> validate(fields[name]?.value ?: "") == null }
    val isDirty get() = fields.values.any { it.dirty }

    fun value(name: String): String = fields[name]?.value ?: ""

    fun visibleError(name: String): String? = fields[name]?.takeIf { it.touched }?.error

    companion object {
        fun loginForm(): FormState =
            FormState(
                mapOf("email" to FormFieldState("email"), "password" to FormFieldState("password")),
                mapOf(
                    "email" to { v: String ->
                        when {
                            v.isBlank() -> "required"
                            !Validator.EMAIL_RE.matches(v.trim()) -> "email"
                            else -> null
                        }
                    },
                    "password" to { v: String -> if (v.isEmpty()) "required" else null },
                ),
            )

        fun registerForm(): FormState =
            FormState(
                mapOf(
                    "displayName" to FormFieldState("displayName"),
                    "email" to FormFieldState("email"),
                    "password" to FormFieldState("password"),
                ),
                mapOf(
                    "displayName" to { v: String -> if (v.isBlank()) "required" else null },
                    "email" to { v: String ->
                        when {
                            v.isBlank() -> "required"
                            !Validator.EMAIL_RE.matches(v.trim()) -> "email"
                            else -> null
                        }
                    },
                    "password" to { v: String ->
                        when {
                            v.length < 10 -> "length"
                            Passwords.strength(v).score < 2 -> "weak"
                            else -> null
                        }
                    },
                ),
            )
    }
}

/** Focus order + announcements for keyboard/screen-reader users. */
object Accessibility {
    data class Focusable(
        val id: String,
        val label: String,
        val tabIndex: Int = 0,
        val disabled: Boolean = false,
        val hidden: Boolean = false,
    )

    fun tabOrder(items: List<Focusable>): List<Focusable> =
        items
            .filter { !it.disabled && !it.hidden && it.tabIndex >= 0 }
            .sortedWith(compareBy<Focusable> { if (it.tabIndex == 0) Int.MAX_VALUE else it.tabIndex })

    fun nextFocus(
        items: List<Focusable>,
        currentId: String?,
        backwards: Boolean = false,
    ): String? {
        val order = tabOrder(items)
        if (order.isEmpty()) return null
        val idx = order.indexOfFirst { it.id == currentId }
        if (idx < 0) return if (backwards) order.last().id else order.first().id
        val next =
            if (backwards) {
                (idx - 1 + order.size) % order.size
            } else {
                (idx + 1) % order.size
            }
        return order[next].id
    }

    /** Roving tabindex for timeline clips: arrows move, Home/End jump. */
    fun rovingIndex(
        current: Int,
        key: String,
        count: Int,
        pageSize: Int = 10,
    ): Int {
        if (count <= 0) return -1
        return when (key) {
            "Right", "Down" -> min(count - 1, current + 1)
            "Left", "Up" -> max(0, current - 1)
            "Home" -> 0
            "End" -> count - 1
            "PageDown" -> min(count - 1, current + pageSize)
            "PageUp" -> max(0, current - pageSize)
            else -> current
        }
    }

    fun announceClip(
        clip: Clip,
        fps: Int,
        locale: String = "es",
    ): String {
        val start = Timecode.fromFrames(clip.startFrame, fps)
        val duration = Timecode.formatMs(FrameMath.framesToMs(clip.durationFrames, fps))
        return if (locale.startsWith("es")) {
            "${clip.name}, empieza en $start, dura $duration"
        } else {
            "${clip.name}, starts at $start, lasts $duration"
        }
    }
}
