package com.rotalex.videostudio.core.engine.collab

/**
 * Identity, roles and capability model for the collaboration engine (#105).
 *
 * Everything here is pure and deterministic: identifiers are validated value
 * classes, roles map to a fixed capability matrix, and outcomes are explicit
 * instead of exceptions for expected domain failures.
 */

/** Validates a raw identifier segment. Ids are lowercase, URL-safe, bounded. */
internal fun validateId(
    raw: String,
    kind: String,
): String {
    require(raw.isNotBlank()) { "$kind id must not be blank" }
    require(raw.length in 1..128) { "$kind id length ${raw.length} outside 1..128" }
    require(raw.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' || it == '@' }) {
        "$kind id '$raw' contains illegal characters"
    }
    require(!raw.startsWith("-") && !raw.endsWith("-")) { "$kind id '$raw' must not start/end with '-'" }
    return raw
}

@JvmInline value class UserId(
    val value: String,
) {
    init {
        validateId(value, "user")
    }

    override fun toString(): String = value
}

@JvmInline value class VideoId(
    val value: String,
) {
    init {
        validateId(value, "video")
    }

    override fun toString(): String = value
}

@JvmInline value class ProjectId(
    val value: String,
) {
    init {
        validateId(value, "project")
    }

    override fun toString(): String = value
}

@JvmInline value class CommentId(
    val value: String,
) {
    init {
        validateId(value, "comment")
    }

    override fun toString(): String = value
}

@JvmInline value class ThreadId(
    val value: String,
) {
    init {
        validateId(value, "thread")
    }

    override fun toString(): String = value
}

@JvmInline value class RoundId(
    val value: String,
) {
    init {
        validateId(value, "round")
    }

    override fun toString(): String = value
}

@JvmInline value class GateId(
    val value: String,
) {
    init {
        validateId(value, "gate")
    }

    override fun toString(): String = value
}

@JvmInline value class ChangeRequestId(
    val value: String,
) {
    init {
        validateId(value, "change-request")
    }

    override fun toString(): String = value
}

@JvmInline value class SessionId(
    val value: String,
) {
    init {
        validateId(value, "session")
    }

    override fun toString(): String = value
}

@JvmInline value class NotificationId(
    val value: String,
) {
    init {
        validateId(value, "notification")
    }

    override fun toString(): String = value
}

@JvmInline value class AttachmentId(
    val value: String,
) {
    init {
        validateId(value, "attachment")
    }

    override fun toString(): String = value
}

/** Roles a participant can hold on a video/project. Ordered by privilege. */
enum class Role(
    val privilege: Int,
) {
    GUEST(0),
    VIEWER(1),
    REVIEWER(2),
    EDITOR(3),
    ADMIN(4),
    OWNER(5),
    ;

    fun atLeast(other: Role): Boolean = privilege >= other.privilege

    fun max(other: Role): Role = if (privilege >= other.privilege) this else other

    fun min(other: Role): Role = if (privilege <= other.privilege) this else other

    companion object {
        fun parse(raw: String): Role? = entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/** Fine-grained actions guarded by [RolePermissions]. */
enum class Capability {
    VIEW_VIDEO,
    POST_COMMENT,
    REPLY,
    EDIT_OWN_COMMENT,
    EDIT_ANY_COMMENT,
    DELETE_OWN_COMMENT,
    DELETE_ANY_COMMENT,
    RESOLVE_THREAD,
    REOPEN_THREAD,
    ASSIGN_THREAD,
    MANAGE_TAGS,
    CREATE_ROUND,
    CLOSE_ROUND,
    APPROVE_GATE,
    REQUEST_CHANGES,
    MANAGE_GATES,
    MANAGE_PARTICIPANTS,
    EDIT_TIMELINE,
    VIEW_AUDIT,
    EXPORT_REVIEW,
    MANAGE_NOTIFICATION_RULES,
    FORCE_MERGE,
}

/**
 * Fixed role -> capability matrix. Deliberately a table, not inheritance
 * arithmetic, so a reviewer can audit exactly what each role may do.
 */
object RolePermissions {
    private val matrix: Map<Role, Set<Capability>> =
        mapOf(
            Role.GUEST to setOf(Capability.VIEW_VIDEO),
            Role.VIEWER to setOf(Capability.VIEW_VIDEO, Capability.MANAGE_NOTIFICATION_RULES),
            Role.REVIEWER to
                setOf(
                    Capability.VIEW_VIDEO,
                    Capability.POST_COMMENT,
                    Capability.REPLY,
                    Capability.EDIT_OWN_COMMENT,
                    Capability.DELETE_OWN_COMMENT,
                    Capability.RESOLVE_THREAD,
                    Capability.REOPEN_THREAD,
                    Capability.APPROVE_GATE,
                    Capability.REQUEST_CHANGES,
                    Capability.MANAGE_NOTIFICATION_RULES,
                    Capability.EXPORT_REVIEW,
                ),
            Role.EDITOR to
                setOf(
                    Capability.VIEW_VIDEO,
                    Capability.POST_COMMENT,
                    Capability.REPLY,
                    Capability.EDIT_OWN_COMMENT,
                    Capability.DELETE_OWN_COMMENT,
                    Capability.RESOLVE_THREAD,
                    Capability.REOPEN_THREAD,
                    Capability.ASSIGN_THREAD,
                    Capability.MANAGE_TAGS,
                    Capability.CREATE_ROUND,
                    Capability.APPROVE_GATE,
                    Capability.REQUEST_CHANGES,
                    Capability.EDIT_TIMELINE,
                    Capability.MANAGE_NOTIFICATION_RULES,
                    Capability.EXPORT_REVIEW,
                    Capability.VIEW_AUDIT,
                ),
            Role.ADMIN to Capability.entries.toSet() - Capability.FORCE_MERGE,
            Role.OWNER to Capability.entries.toSet(),
        )

    fun capabilities(role: Role): Set<Capability> = matrix.getValue(role)

    fun can(
        role: Role,
        capability: Capability,
    ): Boolean = capability in matrix.getValue(role)

    /** Capabilities [role] has that [other] lacks; useful for invite previews. */
    fun difference(
        role: Role,
        other: Role,
    ): Set<Capability> = capabilities(role) - capabilities(other)

    /** Lowest role that holds [capability], or null if nobody does. */
    fun minimumRole(capability: Capability): Role? = Role.entries.sortedBy { it.privilege }.firstOrNull { can(it, capability) }

    fun require(
        role: Role,
        capability: Capability,
    ): Outcome<Unit> =
        if (can(role, capability)) {
            Outcome.Ok(Unit)
        } else {
            Outcome.Err(CollabError.Forbidden(role, capability))
        }
}

/** A participant of a video with a role and display metadata. */
data class Participant(
    val userId: UserId,
    val displayName: String,
    val role: Role,
    val invitedBy: UserId? = null,
    val joinedAtMicros: Long = 0L,
    val muted: Boolean = false,
) {
    init {
        require(displayName.isNotBlank()) { "displayName must not be blank" }
        require(displayName.length <= 80) { "displayName too long" }
    }

    fun can(capability: Capability): Boolean = !muted && RolePermissions.can(role, capability)
}

/** Expected domain failures. Programming errors still throw. */
sealed interface CollabError {
    data class Forbidden(
        val role: Role,
        val capability: Capability,
    ) : CollabError

    data class NotFound(
        val entityKind: String,
        val entityId: String,
    ) : CollabError

    data class InvalidTransition(
        val entityKind: String,
        val from: String,
        val to: String,
    ) : CollabError

    data class Validation(
        val field: String,
        val message: String,
    ) : CollabError

    data class Conflict(
        val entityId: String,
        val field: String,
        val detail: String,
    ) : CollabError

    data class Expired(
        val entityKind: String,
        val entityId: String,
        val expiredAtMicros: Long,
    ) : CollabError

    data class Duplicate(
        val entityKind: String,
        val entityId: String,
    ) : CollabError

    data class GateBlocked(
        val gateId: GateId,
        val reasons: List<String>,
    ) : CollabError

    fun describe(): String =
        when (this) {
            is Forbidden -> "role $role lacks capability $capability"
            is NotFound -> "$entityKind '$entityId' not found"
            is InvalidTransition -> "$entityKind cannot move $from -> $to"
            is Validation -> "$field: $message"
            is Conflict -> "conflict on $entityId.$field: $detail"
            is Expired -> "$entityKind '$entityId' expired at $expiredAtMicros"
            is Duplicate -> "$entityKind '$entityId' already exists"
            is GateBlocked -> "gate $gateId blocked: ${reasons.joinToString("; ")}"
        }
}

/** Explicit success/failure without exceptions for domain rules. */
sealed interface Outcome<out T> {
    data class Ok<out T>(
        val value: T,
    ) : Outcome<T>

    data class Err(
        val error: CollabError,
    ) : Outcome<Nothing>

    val isOk: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): CollabError? = (this as? Err)?.error

    fun <R> map(transform: (T) -> R): Outcome<R> =
        when (this) {
            is Ok -> Ok(transform(value))
            is Err -> this
        }

    fun <R> flatMap(transform: (T) -> Outcome<R>): Outcome<R> =
        when (this) {
            is Ok -> transform(value)
            is Err -> this
        }

    fun onOk(block: (T) -> Unit): Outcome<T> {
        if (this is Ok) block(value)
        return this
    }

    fun onErr(block: (CollabError) -> Unit): Outcome<T> {
        if (this is Err) block(error)
        return this
    }
}

/** Extension (not member) so Err : Outcome<Nothing> bridges cannot miscast. */
fun <T> Outcome<T>.getOrElse(fallback: (CollabError) -> T): T =
    when (this) {
        is Outcome.Ok -> value
        is Outcome.Err -> fallback(error)
    }

fun <T> ok(value: T): Outcome<T> = Outcome.Ok(value)

fun <T> err(error: CollabError): Outcome<T> = Outcome.Err(error)

/** Collects the first error, or all values, preserving input order. */
fun <T> List<Outcome<T>>.sequence(): Outcome<List<T>> {
    val values = ArrayList<T>(size)
    for (item in this) {
        when (item) {
            is Outcome.Ok -> values.add(item.value)
            is Outcome.Err -> return item
        }
    }
    return Outcome.Ok(values)
}

/** Deterministic FNV-1a 64-bit hash, used for colours, buckets and checksums. */
object StableHash {
    fun fnv1a64(text: String): Long {
        var hash = -3750763034362895579L // offset basis
        for (byte in text.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L // FNV prime; overflow is intended
        }
        return hash
    }

    fun hex(text: String): String = fnv1a64(text).toULong().toString(16).padStart(16, '0')

    /** Stable bucket in [0, buckets) for any key; never negative. */
    fun bucket(
        key: String,
        buckets: Int,
    ): Int {
        require(buckets > 0) { "buckets must be positive" }
        return ((fnv1a64(key) ushr 1) % buckets).toInt()
    }
}

/** Injected time source. Logic never reads the wall clock directly. */
fun interface CollabClock {
    fun nowMicros(): Long
}

/** Manual clock for tests and deterministic replay. */
class ManualClock(
    startMicros: Long = 0L,
) : CollabClock {
    var currentMicros: Long = startMicros
        private set

    override fun nowMicros(): Long = currentMicros

    fun advance(deltaMicros: Long) {
        require(deltaMicros >= 0) { "clock must not move backwards" }
        currentMicros += deltaMicros
    }

    fun set(micros: Long) {
        currentMicros = micros
    }
}

/** Injected id source so replays produce identical ids. */
interface IdGenerator {
    fun next(prefix: String): String
}

/** Sequential deterministic ids: `prefix-000001`, `prefix-000002`, ... */
class SequentialIdGenerator(
    start: Long = 1L,
) : IdGenerator {
    private var counter: Long = start

    override fun next(prefix: String): String {
        require(prefix.isNotBlank()) { "prefix must not be blank" }
        val id = "$prefix-" + counter.toString().padStart(6, '0')
        counter++
        return id
    }

    fun peekCounter(): Long = counter
}

/** Seeded xorshift64 RNG; the only randomness allowed in this package. */
class SeededRandom(
    seed: Long,
) {
    private var state: Long = if (seed == 0L) 0x2545F4914F6CDD1DL else seed

    fun nextLong(): Long {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        state = x
        return x
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return ((nextLong() ushr 1) % bound).toInt()
    }

    fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from empty list" }
        return items[nextInt(items.size)]
    }

    fun shuffled(items: List<String>): List<String> {
        val copy = items.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }
}

object TimeUnits {
    const val MICROS_PER_MILLI: Long = 1_000L
    const val MICROS_PER_SECOND: Long = 1_000_000L
    const val MICROS_PER_MINUTE: Long = 60_000_000L
    const val MICROS_PER_HOUR: Long = 3_600_000_000L
    const val MICROS_PER_DAY: Long = 86_400_000_000L

    fun minutes(n: Long): Long = n * MICROS_PER_MINUTE

    fun hours(n: Long): Long = n * MICROS_PER_HOUR

    fun days(n: Long): Long = n * MICROS_PER_DAY

    /** Human duration like `2d 3h`, `45m`, `30s`; deterministic, locale-free. */
    fun humanize(micros: Long): String {
        val abs = if (micros < 0) -micros else micros
        val sign = if (micros < 0) "-" else ""
        val days = abs / MICROS_PER_DAY
        val hours = (abs % MICROS_PER_DAY) / MICROS_PER_HOUR
        val mins = (abs % MICROS_PER_HOUR) / MICROS_PER_MINUTE
        val secs = (abs % MICROS_PER_MINUTE) / MICROS_PER_SECOND
        return sign +
            when {
                days > 0 -> if (hours > 0) "${days}d ${hours}h" else "${days}d"
                hours > 0 -> if (mins > 0) "${hours}h ${mins}m" else "${hours}h"
                mins > 0 -> if (secs > 0) "${mins}m ${secs}s" else "${mins}m"
                else -> "${secs}s"
            }
    }
}
