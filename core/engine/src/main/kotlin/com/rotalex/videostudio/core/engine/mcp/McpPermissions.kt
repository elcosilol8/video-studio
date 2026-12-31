package com.rotalex.videostudio.core.engine.mcp

/**
 * Permission model for the thin MCP server.
 *
 * The server exposes ~10 operations; none of them may touch the filesystem
 * outside an explicit workspace root, spawn processes, or reach the network.
 * Every tool declares a [ToolRisk]; the operator picks an allowlist policy,
 * and each call is checked before validation so a denied tool leaks nothing
 * about its argument shape. Decisions are returned as values (never thrown
 * across the transport) and recorded in a bounded audit ring.
 */

/** Risk class of a tool, ordered from safest to most dangerous. */
public enum class ToolRisk {
    /** Pure computation over the arguments; no state read or written. */
    READ_ONLY,

    /** Reads engine state (registry, cache statistics, project metadata). */
    STATE_READ,

    /** Writes derived artifacts inside the workspace (plans, generated HTML). */
    WORKSPACE_WRITE,

    /** Starts a render or another long, resource-heavy job. */
    JOB_START,
    ;

    /** True when this risk is at or below [ceiling]. */
    public fun within(ceiling: ToolRisk): Boolean = ordinal <= ceiling.ordinal
}

/** Outcome of a permission check. */
public sealed interface PermissionDecision {
    /** Call may proceed. */
    public data object Allowed : PermissionDecision

    /** Call is refused; [reason] is safe to show to the client. */
    public data class Denied(
        public val reason: String,
    ) : PermissionDecision
}

/**
 * Allowlist policy: a tool runs only when its name is allowed (or the
 * allowlist is empty meaning "all registered") *and* its risk is within
 * [maxRisk], and it is not on the explicit [denylist]. The denylist always
 * wins, which lets an operator kill one tool without rewriting the policy.
 */
public data class McpPermissionPolicy(
    public val allowlist: Set<String> = emptySet(),
    public val denylist: Set<String> = emptySet(),
    public val maxRisk: ToolRisk = ToolRisk.WORKSPACE_WRITE,
    public val workspaceRoot: String? = null,
    public val maxCallsPerMinute: Int = 240,
) {
    init {
        require(maxCallsPerMinute in 1..100_000) { "maxCallsPerMinute out of range" }
        require(allowlist.intersect(denylist).isEmpty()) {
            "a tool cannot be both allowlisted and denylisted: ${allowlist.intersect(denylist)}"
        }
        if (workspaceRoot != null) {
            require(workspaceRoot.isNotBlank() && !workspaceRoot.contains("..")) {
                "workspaceRoot must be a plain absolute path without '..'"
            }
        }
    }

    /** Decides whether [tool] with [risk] may run under this policy. */
    public fun decide(
        tool: String,
        risk: ToolRisk,
    ): PermissionDecision =
        when {
            tool in denylist -> PermissionDecision.Denied("tool is denylisted by operator policy")
            allowlist.isNotEmpty() && tool !in allowlist ->
                PermissionDecision.Denied("tool is not on the operator allowlist")
            !risk.within(maxRisk) ->
                PermissionDecision.Denied("tool risk $risk exceeds policy ceiling $maxRisk")
            else -> PermissionDecision.Allowed
        }

    /** JSON summary for `initialize` / diagnostics; never includes secrets. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "allowlist" to JsonValue.Arr(allowlist.sorted().map { JsonValue.Str(it) }),
            "denylist" to JsonValue.Arr(denylist.sorted().map { JsonValue.Str(it) }),
            "maxRisk" to JsonValue.Str(maxRisk.name),
            "workspaceRoot" to jsonStrOrNull(workspaceRoot),
            "maxCallsPerMinute" to JsonValue.Num.of(maxCallsPerMinute),
        )

    public companion object {
        /** Safest preset: read-only and state-read tools only. */
        public fun readOnly(workspaceRoot: String? = null): McpPermissionPolicy =
            McpPermissionPolicy(maxRisk = ToolRisk.STATE_READ, workspaceRoot = workspaceRoot)

        /** Default preset: everything except starting jobs. */
        public fun standard(workspaceRoot: String? = null): McpPermissionPolicy =
            McpPermissionPolicy(maxRisk = ToolRisk.WORKSPACE_WRITE, workspaceRoot = workspaceRoot)

        /** Full preset including job starts; still allowlist-bound when names are given. */
        public fun full(workspaceRoot: String? = null): McpPermissionPolicy =
            McpPermissionPolicy(maxRisk = ToolRisk.JOB_START, workspaceRoot = workspaceRoot)
    }
}

/**
 * Path guard for workspace-relative arguments. Rejects absolute paths,
 * `..` segments, NUL bytes, backslash separators, and empty segments, then
 * joins the remainder under the workspace root. Pure string logic: the MCP
 * layer never touches the filesystem itself.
 */
public object WorkspacePathGuard {
    private val FORBIDDEN = charArrayOf('\u0000', '\\')

    /** Validates [relativePath] and returns the joined absolute path, or throws [JsonRpcException]. */
    public fun resolve(
        workspaceRoot: String?,
        relativePath: String,
    ): String {
        val root =
            workspaceRoot
                ?: throw JsonRpcException(
                    JsonRpcError(
                        RpcErrorCodes.PERMISSION_DENIED,
                        "no workspace root is configured; path arguments are disabled",
                    ),
                )
        val normalized = normalize(relativePath)
        return root.trimEnd('/') + "/" + normalized
    }

    /** Normalizes and validates a workspace-relative path; throws on any escape attempt. */
    public fun normalize(relativePath: String): String {
        fun reject(reason: String): Nothing =
            throw JsonRpcException(
                JsonRpcError.invalidParams("invalid workspace path '$relativePath': $reason"),
            )
        if (relativePath.isBlank()) reject("path is empty")
        if (relativePath.length > 512) reject("path exceeds 512 chars")
        if (relativePath.any { it in FORBIDDEN }) reject("path contains forbidden characters")
        if (relativePath.startsWith("/")) reject("absolute paths are not allowed")
        if (relativePath.length >= 2 && relativePath[1] == ':' && relativePath[0].isLetter()) {
            reject("drive-qualified paths are not allowed")
        }
        val segments = relativePath.split('/')
        for (segment in segments) {
            when {
                segment.isEmpty() -> reject("empty path segment")
                segment == "." -> reject("'.' segments are not allowed")
                segment == ".." -> reject("'..' segments are not allowed")
                segment.startsWith(".") && segment.length > 1 ->
                    reject("hidden segments are not allowed: '$segment'")
            }
        }
        return segments.joinToString("/")
    }

    /** True when [relativePath] passes [normalize] without throwing. */
    public fun isSafe(relativePath: String): Boolean =
        try {
            normalize(relativePath)
            true
        } catch (e: JsonRpcException) {
            false
        }
}

/** Sliding-window rate limiter with an injectable clock for deterministic tests. */
public class RateLimiter(
    private val maxCallsPerMinute: Int,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val hits = ArrayDeque<Long>()

    init {
        require(maxCallsPerMinute >= 1) { "maxCallsPerMinute must be positive" }
    }

    /**
     * Records one call attempt. Returns null when allowed, or the number of
     * milliseconds the caller should wait when the window is full.
     */
    @Synchronized
    public fun tryAcquire(): Long? {
        val now = clockMillis()
        while (hits.isNotEmpty() && now - hits.first() >= WINDOW_MILLIS) hits.removeFirst()
        if (hits.size >= maxCallsPerMinute) {
            return (hits.first() + WINDOW_MILLIS - now).coerceAtLeast(1)
        }
        hits.addLast(now)
        return null
    }

    /** Calls recorded inside the current window. */
    @Synchronized
    public fun currentWindowCount(): Int {
        val now = clockMillis()
        while (hits.isNotEmpty() && now - hits.first() >= WINDOW_MILLIS) hits.removeFirst()
        return hits.size
    }

    /** Clears the window (operator action / tests). */
    @Synchronized
    public fun reset() {
        hits.clear()
    }

    public companion object {
        public const val WINDOW_MILLIS: Long = 60_000
    }
}

/** One audit record: who called what, and how it ended. Arguments are never stored. */
public data class AuditEntry(
    public val sequence: Long,
    public val atMillis: Long,
    public val tool: String,
    public val risk: ToolRisk?,
    public val outcome: String,
    public val detail: String? = null,
) {
    /** JSON form for diagnostics tools. */
    public fun toJson(): JsonValue.Obj {
        var obj =
            jsonObjOf(
                "sequence" to JsonValue.Num.of(sequence),
                "atMillis" to JsonValue.Num.of(atMillis),
                "tool" to JsonValue.Str(tool),
                "risk" to jsonStrOrNull(risk?.name),
                "outcome" to JsonValue.Str(outcome),
            )
        if (detail != null) obj = obj.with("detail", JsonValue.Str(detail))
        return obj
    }
}

/** Bounded in-memory audit ring; oldest entries drop off, sequence numbers never reuse. */
public class AuditLog(
    private val capacity: Int = 512,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = ArrayDeque<AuditEntry>()
    private var nextSequence = 1L

    init {
        require(capacity >= 1) { "capacity must be positive" }
    }

    /** Appends an entry and returns it. */
    @Synchronized
    public fun record(
        tool: String,
        risk: ToolRisk?,
        outcome: String,
        detail: String? = null,
    ): AuditEntry {
        val entry = AuditEntry(nextSequence++, clockMillis(), tool, risk, outcome, detail)
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
        return entry
    }

    /** Most recent [limit] entries, oldest first. */
    @Synchronized
    public fun recent(limit: Int = 50): List<AuditEntry> = entries.toList().takeLast(limit.coerceAtLeast(0))

    /** Total entries currently retained. */
    @Synchronized
    public fun size(): Int = entries.size

    /** Count of retained entries with the given [outcome]. */
    @Synchronized
    public fun countOutcome(outcome: String): Int = entries.count { it.outcome == outcome }
}

/** Well-known audit outcomes. */
public object AuditOutcomes {
    public const val OK: String = "ok"
    public const val DENIED: String = "denied"
    public const val INVALID: String = "invalid"
    public const val RATE_LIMITED: String = "rate_limited"
    public const val ERROR: String = "error"
    public const val UNKNOWN_TOOL: String = "unknown_tool"
}
