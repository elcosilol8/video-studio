package com.rotalex.videostudio.core.engine.mcp2

/**
 * Tamper-evident audit log.
 *
 * Every tool call — allowed, denied, dry-run, approved, failed — appends one
 * entry chained to the previous by SHA-256 over the canonical entry JSON.
 * Editing or deleting history breaks the chain at a detectable point, which
 * is the property an operator needs when an AI agent acted on an account and
 * someone asks "what exactly did it do, and who authorized it?".
 *
 * Arguments are redacted before hashing and storage; the fingerprint of the
 * original arguments is kept so a replay can prove which call happened
 * without retaining secrets.
 */
enum class AuditOutcome(
    val label: String,
) {
    ALLOWED("allowed"),
    DENIED("denied"),
    DRY_RUN("dry_run"),
    APPROVAL_REQUESTED("approval_requested"),
    APPROVED("approved"),
    REJECTED("rejected"),
    FAILED("failed"),
    REPLAYED("replayed"),
    ;

    companion object {
        fun fromLabel(label: String): AuditOutcome? = entries.firstOrNull { it.label == label }
    }
}

data class AuditEntry(
    val sequence: Long,
    val id: String,
    val atMs: Long,
    val accountId: String,
    val principalId: String,
    val principalKind: PrincipalKind,
    val grantId: String,
    val toolName: String,
    val outcome: AuditOutcome,
    val riskTier: RiskTier,
    /** Redacted arguments as stored. */
    val arguments: JsonObject,
    /** Fingerprint of the original (unredacted) effective arguments. */
    val argumentsFingerprint: String,
    val costUnits: Long,
    val durationMs: Long,
    val errorCode: String? = null,
    val approvalId: String? = null,
    val planToken: String? = null,
    val idempotencyKey: String? = null,
    val previousHash: String,
    val hash: String,
) {
    /** Canonical form that is hashed; excludes [hash] itself. */
    fun hashableJson(): JsonObject =
        jObj(
            "sequence" to jNum(sequence),
            "id" to jStr(id),
            "atMs" to jNum(atMs),
            "accountId" to jStr(accountId),
            "principalId" to jStr(principalId),
            "principalKind" to jStr(principalKind.label),
            "grantId" to jStr(grantId),
            "toolName" to jStr(toolName),
            "outcome" to jStr(outcome.label),
            "riskTier" to jStr(riskTier.label),
            "arguments" to arguments,
            "argumentsFingerprint" to jStr(argumentsFingerprint),
            "costUnits" to jNum(costUnits),
            "durationMs" to jNum(durationMs),
            "errorCode" to errorCode.toJson(),
            "approvalId" to approvalId.toJson(),
            "planToken" to planToken.toJson(),
            "idempotencyKey" to idempotencyKey.toJson(),
            "previousHash" to jStr(previousHash),
        )

    fun toJson(): JsonObject = hashableJson().with("hash", jStr(hash))

    companion object {
        const val GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"

        fun computeHash(entryWithoutHash: JsonObject): String = Sha256.fingerprint(entryWithoutHash)

        fun fromJson(json: JsonObject): AuditEntry? {
            val outcome = json.string("outcome")?.let { AuditOutcome.fromLabel(it) } ?: return null
            val kind = json.string("principalKind")?.let { PrincipalKind.fromLabel(it) } ?: return null
            val tier = json.string("riskTier")?.let { RiskTier.fromLabel(it) } ?: return null
            return AuditEntry(
                sequence = json.long("sequence") ?: return null,
                id = json.string("id") ?: return null,
                atMs = json.long("atMs") ?: return null,
                accountId = json.string("accountId") ?: return null,
                principalId = json.string("principalId") ?: return null,
                principalKind = kind,
                grantId = json.string("grantId") ?: return null,
                toolName = json.string("toolName") ?: return null,
                outcome = outcome,
                riskTier = tier,
                arguments = json.obj("arguments") ?: JsonObject.EMPTY,
                argumentsFingerprint = json.string("argumentsFingerprint") ?: return null,
                costUnits = json.long("costUnits") ?: 0,
                durationMs = json.long("durationMs") ?: 0,
                errorCode = json.string("errorCode"),
                approvalId = json.string("approvalId"),
                planToken = json.string("planToken"),
                idempotencyKey = json.string("idempotencyKey"),
                previousHash = json.string("previousHash") ?: return null,
                hash = json.string("hash") ?: return null,
            )
        }
    }
}

data class AuditAppendRequest(
    val atMs: Long,
    val accountId: String,
    val principalId: String,
    val principalKind: PrincipalKind,
    val grantId: String,
    val toolName: String,
    val outcome: AuditOutcome,
    val riskTier: RiskTier,
    val arguments: JsonObject,
    val costUnits: Long = 0,
    val durationMs: Long = 0,
    val errorCode: String? = null,
    val approvalId: String? = null,
    val planToken: String? = null,
    val idempotencyKey: String? = null,
)

class AuditLog(
    private val seed: Long = 7L,
) {
    private val entries = ArrayList<AuditEntry>()
    private val rng = SeededRng(seed)

    val size: Int get() = entries.size

    fun lastHash(): String = entries.lastOrNull()?.hash ?: AuditEntry.GENESIS_HASH

    fun all(): List<AuditEntry> = entries.toList()

    fun append(request: AuditAppendRequest): AuditEntry {
        val sequence = entries.size.toLong() + 1
        val redacted = Redactor.redactJson(request.arguments) as JsonObject
        val draft =
            AuditEntry(
                sequence = sequence,
                id = "aud_${sequence.toString(36).padStart(4, '0')}${rng.nextHex(6)}",
                atMs = request.atMs,
                accountId = request.accountId,
                principalId = request.principalId,
                principalKind = request.principalKind,
                grantId = request.grantId,
                toolName = request.toolName,
                outcome = request.outcome,
                riskTier = request.riskTier,
                arguments = redacted,
                argumentsFingerprint = Sha256.fingerprint(request.arguments),
                costUnits = request.costUnits,
                durationMs = request.durationMs,
                errorCode = request.errorCode,
                approvalId = request.approvalId,
                planToken = request.planToken,
                idempotencyKey = request.idempotencyKey,
                previousHash = lastHash(),
                hash = "",
            )
        val sealed = draft.copy(hash = AuditEntry.computeHash(draft.hashableJson()))
        entries.add(sealed)
        return sealed
    }

    data class Verification(
        val valid: Boolean,
        val entriesChecked: Int,
        val firstBrokenSequence: Long? = null,
        val problem: String? = null,
    ) {
        fun toJson(): JsonObject =
            jObj(
                "valid" to jBool(valid),
                "entriesChecked" to jNum(entriesChecked),
                "firstBrokenSequence" to (firstBrokenSequence?.let { jNum(it) } ?: JsonNull),
                "problem" to problem.toJson(),
            )
    }

    /** Recomputes every hash and link; reports the first inconsistency. */
    fun verify(candidate: List<AuditEntry> = entries): Verification {
        var previousHash = AuditEntry.GENESIS_HASH
        var expectedSequence = 1L
        for (entry in candidate) {
            if (entry.sequence != expectedSequence) {
                return Verification(
                    false,
                    candidate.size,
                    entry.sequence,
                    "sequence gap: expected $expectedSequence, found ${entry.sequence}",
                )
            }
            if (entry.previousHash != previousHash) {
                return Verification(
                    false,
                    candidate.size,
                    entry.sequence,
                    "previousHash does not match the prior entry hash",
                )
            }
            val recomputed = AuditEntry.computeHash(entry.hashableJson())
            if (recomputed != entry.hash) {
                return Verification(
                    false,
                    candidate.size,
                    entry.sequence,
                    "entry hash mismatch (content was modified after sealing)",
                )
            }
            previousHash = entry.hash
            expectedSequence++
        }
        return Verification(true, candidate.size)
    }

    fun query(
        accountId: String,
        toolName: String? = null,
        outcome: AuditOutcome? = null,
        principalId: String? = null,
        fromMs: Long? = null,
        toMs: Long? = null,
        limit: Int = 100,
    ): List<AuditEntry> =
        entries
            .filter { entry ->
                entry.accountId == accountId &&
                    (toolName == null || entry.toolName == toolName) &&
                    (outcome == null || entry.outcome == outcome) &&
                    (principalId == null || entry.principalId == principalId) &&
                    (fromMs == null || entry.atMs >= fromMs) &&
                    (toMs == null || entry.atMs <= toMs)
            }.takeLast(limit)

    /** Aggregate counts for dashboards and anomaly checks. */
    fun summarize(
        accountId: String,
        fromMs: Long,
        toMs: Long,
    ): AuditSummary {
        val window = entries.filter { it.accountId == accountId && it.atMs in fromMs..toMs }
        return AuditSummary(
            total = window.size,
            byOutcome = window.groupingBy { it.outcome.label }.eachCount(),
            byTool = window.groupingBy { it.toolName }.eachCount(),
            byPrincipal = window.groupingBy { it.principalId }.eachCount(),
            totalCostUnits = window.sumOf { it.costUnits },
            deniedCount = window.count { it.outcome == AuditOutcome.DENIED },
            destructiveCount =
                window.count {
                    it.riskTier.level >= RiskTier.DESTRUCTIVE.level && it.outcome == AuditOutcome.ALLOWED
                },
        )
    }

    /** JSON Lines export; one canonical entry per line, chain order. */
    fun exportJsonLines(accountId: String? = null): String =
        entries
            .filter { accountId == null || it.accountId == accountId }
            .joinToString("\n") { it.toJson().canonical() }

    /** Imports an export for verification; does not trust it until [verify] passes. */
    fun importJsonLines(text: String): Outcome<List<AuditEntry>> {
        val parsed = ArrayList<AuditEntry>()
        for ((index, line) in text.lines().withIndex()) {
            if (line.isBlank()) continue
            val json =
                JsonParser.parseOrNull(line) as? JsonObject
                    ?: return Outcome.err(McpFailure.invalidParams("audit line ${index + 1} is not a JSON object"))
            val entry =
                AuditEntry.fromJson(json)
                    ?: return Outcome.err(McpFailure.invalidParams("audit line ${index + 1} is missing required fields"))
            parsed.add(entry)
        }
        return Outcome.ok(parsed)
    }

    /**
     * Retention: entries older than [cutoffMs] may be archived, but only as a
     * prefix, and the archive anchor (last archived hash) must be retained so
     * the remaining chain still verifies against it.
     */
    fun archiveBefore(cutoffMs: Long): ArchiveResult {
        val splitIndex = entries.indexOfFirst { it.atMs >= cutoffMs }
        val archiveCount = if (splitIndex == -1) entries.size else splitIndex
        if (archiveCount == 0) return ArchiveResult(emptyList(), AuditEntry.GENESIS_HASH, entries.size)
        val archived = entries.take(archiveCount)
        val anchor = archived.last().hash
        repeat(archiveCount) { entries.removeAt(0) }
        // Renumbering would break hashes; remaining entries keep their sequence
        // and previousHash, and verification starts from the anchor.
        return ArchiveResult(archived, anchor, entries.size)
    }

    fun verifyFromAnchor(
        anchorHash: String,
        anchorSequence: Long,
    ): Verification {
        var previousHash = anchorHash
        var expectedSequence = anchorSequence + 1
        for (entry in entries) {
            if (entry.sequence != expectedSequence ||
                entry.previousHash != previousHash ||
                AuditEntry.computeHash(entry.hashableJson()) != entry.hash
            ) {
                return Verification(false, entries.size, entry.sequence, "chain broken after archive anchor")
            }
            previousHash = entry.hash
            expectedSequence++
        }
        return Verification(true, entries.size)
    }

    data class ArchiveResult(
        val archived: List<AuditEntry>,
        val anchorHash: String,
        val remaining: Int,
    )
}

data class AuditSummary(
    val total: Int,
    val byOutcome: Map<String, Int>,
    val byTool: Map<String, Int>,
    val byPrincipal: Map<String, Int>,
    val totalCostUnits: Long,
    val deniedCount: Int,
    val destructiveCount: Int,
) {
    fun toJson(): JsonObject =
        jObj(
            "total" to jNum(total),
            "byOutcome" to JsonObject(byOutcome.mapValues { jNum(it.value) }),
            "byTool" to JsonObject(byTool.mapValues { jNum(it.value) }),
            "byPrincipal" to JsonObject(byPrincipal.mapValues { jNum(it.value) }),
            "totalCostUnits" to jNum(totalCostUnits),
            "deniedCount" to jNum(deniedCount),
            "destructiveCount" to jNum(destructiveCount),
        )
}

/**
 * Anomaly signals over audit data: denial bursts (probing), destructive
 * bursts, cost spikes. Deterministic thresholds; alerting policy lives with
 * the caller.
 */
object AuditAnomalies {
    data class Signal(
        val kind: String,
        val principalId: String,
        val detail: String,
        val count: Int,
    )

    fun detect(
        entries: List<AuditEntry>,
        windowStartMs: Long,
        windowEndMs: Long,
        denialThreshold: Int = 10,
        destructiveThreshold: Int = 5,
        costThreshold: Long = 10_000,
    ): List<Signal> {
        val window = entries.filter { it.atMs in windowStartMs..windowEndMs }
        val signals = ArrayList<Signal>()
        val byPrincipal = window.groupBy { it.principalId }
        for ((principal, own) in byPrincipal) {
            val denied = own.count { it.outcome == AuditOutcome.DENIED }
            if (denied >= denialThreshold) {
                signals.add(
                    Signal(
                        "denial_burst",
                        principal,
                        "$denied denied calls in window (possible permission probing)",
                        denied,
                    ),
                )
            }
            val destructive =
                own.count {
                    it.riskTier.level >= RiskTier.DESTRUCTIVE.level && it.outcome == AuditOutcome.ALLOWED
                }
            if (destructive >= destructiveThreshold) {
                signals.add(
                    Signal(
                        "destructive_burst",
                        principal,
                        "$destructive destructive calls in window",
                        destructive,
                    ),
                )
            }
            val cost = own.sumOf { it.costUnits }
            if (cost >= costThreshold) {
                signals.add(
                    Signal(
                        "cost_spike",
                        principal,
                        "$cost cost units in window",
                        own.size,
                    ),
                )
            }
            val distinctTools = own.map { it.toolName }.toSet().size
            if (distinctTools >= 25) {
                signals.add(
                    Signal(
                        "tool_sweep",
                        principal,
                        "called $distinctTools distinct tools in window",
                        distinctTools,
                    ),
                )
            }
        }
        return signals.sortedWith(compareBy({ it.kind }, { it.principalId }))
    }
}
