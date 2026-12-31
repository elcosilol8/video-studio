package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — append-only, hash-chained audit log.
 *
 * Each entry commits to the previous entry's hash, so deleting or editing
 * history breaks the chain at a detectable position. Entries are values:
 * persistence (file, SQLDelight, object storage) is wiring outside this
 * package. Verification is O(n) and reports the first broken index.
 */

/** Severity of an audit event; drives retention and alerting. */
public enum class AuditSeverity { INFO, NOTICE, WARNING, CRITICAL }

/** Definition of one auditable event type. */
public data class AuditEventType(
    public val id: String,
    public val category: String,
    public val severity: AuditSeverity,
    public val description: String,
    public val retentionDays: Int,
)

/** One immutable audit entry. [hashHex] chains over [previousHashHex]. */
public data class AuditEntry(
    public val sequence: Long,
    public val eventTypeId: String,
    public val actorId: String,
    public val actorKind: PrincipalKind,
    public val accountId: String,
    public val resource: String,
    public val resourceId: String,
    public val occurredAtMs: Long,
    public val details: Map<String, String>,
    public val previousHashHex: String,
    public val hashHex: String,
) {
    /** Canonical bytes the hash commits to (everything except the hash itself). */
    public fun canonicalBytes(): ByteArray =
        canonicalFields(
            sequence.toString(),
            eventTypeId,
            actorId,
            actorKind.name,
            accountId,
            resource,
            resourceId,
            occurredAtMs.toString(),
            details.keys.sorted().joinToString(",") { "$it=${details[it]}" },
            previousHashHex,
        )

    public fun computeHashHex(): String = sha256(canonicalBytes()).toHex()

    public fun hashMatches(): Boolean = constantTimeEquals(computeHashHex(), hashHex.lowercase())
}

/** Result of verifying a chain: intact, or the first broken position and why. */
public data class AuditVerification(
    public val intact: Boolean,
    public val entriesChecked: Int,
    public val firstBrokenIndex: Int?,
    public val problem: String?,
)

/** Append-only audit chain. Not thread-safe; serialize appends in wiring. */
public class AuditChain(
    private val knownEventTypes: Set<String> = AuditEventTypes.all.map { it.id }.toSet(),
) {
    private val entries = ArrayList<AuditEntry>()

    public fun size(): Int = entries.size

    public fun entries(): List<AuditEntry> = entries.toList()

    public fun headHashHex(): String = entries.lastOrNull()?.hashHex ?: GENESIS_HASH

    public fun lastSequence(): Long = entries.lastOrNull()?.sequence ?: 0L

    /**
     * Appends an event. Timestamps must not go backwards (a backwards clock
     * would make the chain ambiguous), and secret-looking detail keys are
     * rejected so credentials never land in the log.
     */
    public fun append(
        eventTypeId: String,
        actorId: String,
        actorKind: PrincipalKind,
        accountId: String,
        resource: String,
        resourceId: String,
        occurredAtMs: Long,
        details: Map<String, String> = emptyMap(),
    ): AuditEntry {
        platformRequire(eventTypeId in knownEventTypes, "audit.unknown_event", "unknown audit event '$eventTypeId'")
        platformRequire(actorId.isNotBlank(), "audit.actor", "actor id must not be blank")
        val last = entries.lastOrNull()
        if (last != null) {
            platformRequire(occurredAtMs >= last.occurredAtMs, "audit.clock", "audit timestamps must not go backwards")
        }
        for (key in details.keys) {
            platformRequire(!isSecretKey(key), "audit.secret", "detail key '$key' looks like a secret; refusing to log it")
        }
        val draft =
            AuditEntry(
                sequence = lastSequence() + 1,
                eventTypeId = eventTypeId,
                actorId = actorId,
                actorKind = actorKind,
                accountId = accountId,
                resource = resource,
                resourceId = resourceId,
                occurredAtMs = occurredAtMs,
                details = details.toMap(),
                previousHashHex = headHashHex(),
                hashHex = "",
            )
        val sealed = draft.copy(hashHex = draft.computeHashHex())
        entries.add(sealed)
        return sealed
    }

    /** Verifies sequence continuity, hash links and entry hashes. */
    public fun verify(): AuditVerification = verifyEntries(entries)

    /** Entries for one account, optionally within a time window. */
    public fun forAccount(
        accountId: String,
        window: TimeWindow? = null,
    ): List<AuditEntry> = entries.filter { it.accountId == accountId && (window == null || it.occurredAtMs in window) }

    /** Entries by one actor. */
    public fun forActor(actorId: String): List<AuditEntry> = entries.filter { it.actorId == actorId }

    /** Entries of one event type. */
    public fun ofType(eventTypeId: String): List<AuditEntry> = entries.filter { it.eventTypeId == eventTypeId }

    /** Counts per event type, for dashboards and anomaly baselines. */
    public fun countByType(): Map<String, Int> = entries.groupingBy { it.eventTypeId }.eachCount()

    /** Counts per actor kind (e.g. how much of the activity is AI-driven). */
    public fun countByActorKind(): Map<PrincipalKind, Int> = entries.groupingBy { it.actorKind }.eachCount()

    /** Most recent [limit] entries, newest first. */
    public fun recent(limit: Int): List<AuditEntry> {
        platformRequire(limit >= 0, "audit.limit", "limit must not be negative")
        return entries.takeLast(limit).reversed()
    }

    public companion object {
        public val GENESIS_HASH: String = "0".repeat(64)

        /** Verifies an arbitrary entry list (e.g. after loading from storage). */
        public fun verifyEntries(entries: List<AuditEntry>): AuditVerification {
            var previousHash = GENESIS_HASH
            var previousSequence = 0L
            var previousTime = Long.MIN_VALUE
            for ((index, entry) in entries.withIndex()) {
                if (entry.sequence != previousSequence + 1) {
                    return AuditVerification(false, index, index, "sequence gap at ${entry.sequence}")
                }
                if (entry.previousHashHex != previousHash) {
                    return AuditVerification(false, index, index, "hash link broken at sequence ${entry.sequence}")
                }
                if (!entry.hashMatches()) {
                    return AuditVerification(false, index, index, "entry hash mismatch at sequence ${entry.sequence}")
                }
                if (entry.occurredAtMs < previousTime) {
                    return AuditVerification(false, index, index, "timestamp goes backwards at sequence ${entry.sequence}")
                }
                previousHash = entry.hashHex
                previousSequence = entry.sequence
                previousTime = entry.occurredAtMs
            }
            return AuditVerification(true, entries.size, null, null)
        }

        /** Rebuilds a chain from stored entries after verifying them. */
        public fun restore(entries: List<AuditEntry>): AuditChain {
            val verification = verifyEntries(entries)
            platformRequire(verification.intact, "audit.restore", "refusing to restore broken chain: ${verification.problem}")
            val chain = AuditChain()
            chain.entries.addAll(entries)
            return chain
        }
    }
}

/** True when a key name suggests a secret value that must never be logged. */
public fun isSecretKey(key: String): Boolean {
    val normalized = key.lowercase().replace("-", "").replace("_", "")
    return listOf(
        "password",
        "passwd",
        "secret",
        "token",
        "apikey",
        "privatekey",
        "credential",
        "authorization",
        "cookie",
        "sessionid",
        "otp",
        "totp",
    ).any { normalized.contains(it) }
}

/** Retention decision for one entry given its event type policy. */
public fun auditEntryExpired(
    entry: AuditEntry,
    nowMs: Long,
): Boolean {
    val type = AuditEventTypes.find(entry.eventTypeId) ?: return false
    val ageMs = nowMs - entry.occurredAtMs
    return ageMs > type.retentionDays.toLong() * 24 * 60 * 60 * 1000
}

/** Catalog of auditable event types with severity and retention policy. */
public object AuditEventTypes {
    public val all: List<AuditEventType> =
        listOf(
            AuditEventType(
                id = "auth.login.success",
                category = "auth",
                severity = AuditSeverity.INFO,
                description = "successful login",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.login.failure",
                category = "auth",
                severity = AuditSeverity.WARNING,
                description = "failed login attempt",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.logout",
                category = "auth",
                severity = AuditSeverity.INFO,
                description = "logout",
                retentionDays = 180,
            ),
            AuditEventType(
                id = "auth.step_up.success",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "step-up authentication succeeded",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.step_up.failure",
                category = "auth",
                severity = AuditSeverity.WARNING,
                description = "step-up authentication failed",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.password.changed",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "password changed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "auth.password.reset_requested",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "password reset requested",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.session.revoked",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "session revoked",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "auth.token.created",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "API token created",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "auth.token.revoked",
                category = "auth",
                severity = AuditSeverity.NOTICE,
                description = "API token revoked",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "auth.token.reuse_detected",
                category = "auth",
                severity = AuditSeverity.CRITICAL,
                description = "refresh token reuse detected; family revoked",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "account.created",
                category = "account",
                severity = AuditSeverity.NOTICE,
                description = "account created",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "account.deleted",
                category = "account",
                severity = AuditSeverity.CRITICAL,
                description = "account deleted",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "account.plan.changed",
                category = "account",
                severity = AuditSeverity.NOTICE,
                description = "billing plan changed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "account.ownership.transferred",
                category = "account",
                severity = AuditSeverity.CRITICAL,
                description = "account ownership transferred",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "team.member.invited",
                category = "team",
                severity = AuditSeverity.INFO,
                description = "team member invited",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "team.member.removed",
                category = "team",
                severity = AuditSeverity.NOTICE,
                description = "team member removed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "team.role.assigned",
                category = "team",
                severity = AuditSeverity.NOTICE,
                description = "role assigned to member",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "project.created",
                category = "project",
                severity = AuditSeverity.INFO,
                description = "project created",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "project.deleted",
                category = "project",
                severity = AuditSeverity.WARNING,
                description = "project deleted",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "project.shared",
                category = "project",
                severity = AuditSeverity.NOTICE,
                description = "project shared outside the account",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "project.exported",
                category = "project",
                severity = AuditSeverity.NOTICE,
                description = "project bundle exported",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "video.published",
                category = "video",
                severity = AuditSeverity.NOTICE,
                description = "video published to a channel",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "video.deleted",
                category = "video",
                severity = AuditSeverity.WARNING,
                description = "video deleted",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "render.enqueued",
                category = "render",
                severity = AuditSeverity.INFO,
                description = "render job enqueued",
                retentionDays = 90,
            ),
            AuditEventType(
                id = "render.failed",
                category = "render",
                severity = AuditSeverity.WARNING,
                description = "render job failed",
                retentionDays = 180,
            ),
            AuditEventType(
                id = "render.quota_exceeded",
                category = "render",
                severity = AuditSeverity.WARNING,
                description = "render quota exceeded",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "backup.created",
                category = "backup",
                severity = AuditSeverity.NOTICE,
                description = "backup created",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "backup.verified",
                category = "backup",
                severity = AuditSeverity.INFO,
                description = "backup integrity verified",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "backup.verification_failed",
                category = "backup",
                severity = AuditSeverity.CRITICAL,
                description = "backup integrity verification failed",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "backup.restored",
                category = "backup",
                severity = AuditSeverity.CRITICAL,
                description = "backup restored",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "backup.deleted",
                category = "backup",
                severity = AuditSeverity.WARNING,
                description = "backup deleted",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "migration.planned",
                category = "migration",
                severity = AuditSeverity.INFO,
                description = "schema migration planned",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "migration.applied",
                category = "migration",
                severity = AuditSeverity.NOTICE,
                description = "schema migration applied",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "migration.rolled_back",
                category = "migration",
                severity = AuditSeverity.WARNING,
                description = "schema migration rolled back",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "migration.failed",
                category = "migration",
                severity = AuditSeverity.CRITICAL,
                description = "schema migration failed",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "import.previewed",
                category = "import",
                severity = AuditSeverity.INFO,
                description = "import bundle previewed",
                retentionDays = 180,
            ),
            AuditEventType(
                id = "import.applied",
                category = "import",
                severity = AuditSeverity.NOTICE,
                description = "import bundle applied",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "import.rejected",
                category = "import",
                severity = AuditSeverity.WARNING,
                description = "import bundle rejected",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "export.created",
                category = "export",
                severity = AuditSeverity.NOTICE,
                description = "export bundle created",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "update.checked",
                category = "update",
                severity = AuditSeverity.INFO,
                description = "update check performed",
                retentionDays = 90,
            ),
            AuditEventType(
                id = "update.installed",
                category = "update",
                severity = AuditSeverity.NOTICE,
                description = "update installed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "update.rolled_back",
                category = "update",
                severity = AuditSeverity.WARNING,
                description = "update rolled back",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "update.signature_rejected",
                category = "update",
                severity = AuditSeverity.CRITICAL,
                description = "update with bad signature rejected",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "security.policy.changed",
                category = "security",
                severity = AuditSeverity.CRITICAL,
                description = "authorization policy changed",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "security.key.rotated",
                category = "security",
                severity = AuditSeverity.CRITICAL,
                description = "encryption key rotated",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "security.key.retired",
                category = "security",
                severity = AuditSeverity.WARNING,
                description = "encryption key retired",
                retentionDays = 1825,
            ),
            AuditEventType(
                id = "security.access_denied",
                category = "security",
                severity = AuditSeverity.WARNING,
                description = "authorization denied",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "mcp.connected",
                category = "mcp",
                severity = AuditSeverity.NOTICE,
                description = "AI agent connected via MCP",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "mcp.operation.executed",
                category = "mcp",
                severity = AuditSeverity.NOTICE,
                description = "AI agent executed an operation",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "mcp.operation.rejected",
                category = "mcp",
                severity = AuditSeverity.WARNING,
                description = "AI agent operation rejected",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "plugin.installed",
                category = "plugin",
                severity = AuditSeverity.WARNING,
                description = "plugin installed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "plugin.removed",
                category = "plugin",
                severity = AuditSeverity.NOTICE,
                description = "plugin removed",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "webhook.created",
                category = "webhook",
                severity = AuditSeverity.NOTICE,
                description = "webhook created",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "webhook.delivery_failed",
                category = "webhook",
                severity = AuditSeverity.WARNING,
                description = "webhook delivery failed",
                retentionDays = 365,
            ),
            AuditEventType(
                id = "design.check_overridden",
                category = "design",
                severity = AuditSeverity.WARNING,
                description = "failing design check overridden",
                retentionDays = 730,
            ),
            AuditEventType(
                id = "quota.raised",
                category = "quota",
                severity = AuditSeverity.NOTICE,
                description = "quota limit raised",
                retentionDays = 730,
            ),
        )

    private val byId: Map<String, AuditEventType> = all.associateBy { it.id }

    public fun find(id: String): AuditEventType? = byId[id]

    public fun require(id: String): AuditEventType = byId[id] ?: throw PlatformException("audit.unknown_event", "unknown audit event '$id'")

    public fun byCategory(category: String): List<AuditEventType> = all.filter { it.category == category }

    public fun atLeastSeverity(severity: AuditSeverity): List<AuditEventType> = all.filter { it.severity.ordinal >= severity.ordinal }

    public fun categories(): Set<String> = all.map { it.category }.toSet()
}
