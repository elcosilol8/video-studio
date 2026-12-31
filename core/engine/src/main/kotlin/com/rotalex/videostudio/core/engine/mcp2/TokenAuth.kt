package com.rotalex.videostudio.core.engine.mcp2

/**
 * Bearer-token authentication for remote MCP access.
 *
 * A token is shown to its owner exactly once at issuance; the store keeps
 * only its SHA-256 hash, bound to a grant. Verification is constant-shape:
 * unknown, revoked and expired tokens all fail with the same error so the
 * endpoint is not an oracle. Rotation issues a successor and revokes the
 * predecessor after a grace window, so a running agent does not break
 * mid-task. Token format carries a prefix for secret scanners
 * (`vsf_` + base32-ish body + checksum) so leaked tokens are recognizable
 * and revocable by pattern.
 */
data class ApiTokenRecord(
    val id: String,
    val accountId: String,
    val principalId: String,
    val grantId: String,
    val tokenHash: String,
    val label: String,
    val createdAtMs: Long,
    val expiresAtMs: Long? = null,
    val revokedAtMs: Long? = null,
    val lastUsedAtMs: Long? = null,
    val useCount: Long = 0,
    /** Token this one replaced during rotation. */
    val rotatedFromId: String? = null,
) {
    fun isUsableAt(nowMs: Long): Boolean = revokedAtMs == null && (expiresAtMs == null || nowMs < expiresAtMs)

    /** Safe view: never includes the hash. */
    fun toJson(): JsonObject =
        jObj(
            "id" to jStr(id),
            "accountId" to jStr(accountId),
            "principalId" to jStr(principalId),
            "grantId" to jStr(grantId),
            "label" to jStr(label),
            "createdAtMs" to jNum(createdAtMs),
            "expiresAtMs" to (expiresAtMs?.let { jNum(it) } ?: JsonNull),
            "revokedAtMs" to (revokedAtMs?.let { jNum(it) } ?: JsonNull),
            "lastUsedAtMs" to (lastUsedAtMs?.let { jNum(it) } ?: JsonNull),
            "useCount" to jNum(useCount),
        )
}

data class IssuedToken(
    val record: ApiTokenRecord,
    /** Plaintext, returned once; never stored or logged. */
    val plaintext: String,
)

class TokenStore(
    private val seed: Long = 31L,
) {
    private val byId = LinkedHashMap<String, ApiTokenRecord>()
    private val byHash = HashMap<String, String>()
    private val rng = SeededRng(seed)
    private var sequence = 0L

    fun issue(
        accountId: String,
        principalId: String,
        grantId: String,
        label: String,
        nowMs: Long,
        expiresAtMs: Long? = null,
        rotatedFromId: String? = null,
    ): IssuedToken {
        sequence++
        val body =
            buildString {
                repeat(32) { append(ALPHABET[rng.nextInt(ALPHABET.length)]) }
            }
        val checksum = Sha256.hex(body).take(6)
        val plaintext = "vsf_${body}_$checksum"
        val record =
            ApiTokenRecord(
                id = "tok_${sequence.toString(36).padStart(4, '0')}${rng.nextHex(6)}",
                accountId = accountId,
                principalId = principalId,
                grantId = grantId,
                tokenHash = Sha256.hex(plaintext),
                label = label,
                createdAtMs = nowMs,
                expiresAtMs = expiresAtMs,
                rotatedFromId = rotatedFromId,
            )
        byId[record.id] = record
        byHash[record.tokenHash] = record.id
        return IssuedToken(record, plaintext)
    }

    /**
     * Verifies a presented token. All failure modes return the same error;
     * the specific reason is available to operators via [inspect] on the id,
     * never to the caller presenting the token.
     */
    fun verify(
        plaintext: String,
        nowMs: Long,
    ): Outcome<ApiTokenRecord> {
        val failure =
            McpFailure(
                ErrorKind.UNAUTHENTICATED,
                "invalid_token",
                "the presented token is not valid",
                hint = "Check the token, or ask the account owner to issue a new one.",
            )
        if (!looksLikeToken(plaintext)) return Outcome.err(failure)
        val id = byHash[Sha256.hex(plaintext)] ?: return Outcome.err(failure)
        val record = byId[id] ?: return Outcome.err(failure)
        if (!record.isUsableAt(nowMs)) return Outcome.err(failure)
        val touched = record.copy(lastUsedAtMs = nowMs, useCount = record.useCount + 1)
        byId[id] = touched
        return Outcome.ok(touched)
    }

    fun revoke(
        id: String,
        nowMs: Long,
    ): ApiTokenRecord? {
        val record = byId[id] ?: return null
        if (record.revokedAtMs != null) return record
        val revoked = record.copy(revokedAtMs = nowMs)
        byId[id] = revoked
        return revoked
    }

    fun revokeAllForPrincipal(
        accountId: String,
        principalId: String,
        nowMs: Long,
    ): Int {
        var count = 0
        for (record in byId.values.toList()) {
            if (record.accountId == accountId &&
                record.principalId == principalId &&
                record.revokedAtMs == null
            ) {
                byId[record.id] = record.copy(revokedAtMs = nowMs)
                count++
            }
        }
        return count
    }

    /**
     * Rotates a token: issues a successor bound to the same grant and sets
     * the predecessor to expire after [graceMs] (or revokes immediately when
     * grace is zero, e.g. after a suspected leak).
     */
    fun rotate(
        id: String,
        nowMs: Long,
        graceMs: Long,
        expiresAtMs: Long? = null,
    ): Outcome<IssuedToken> {
        val current =
            byId[id]
                ?: return Outcome.err(McpFailure.notFound("token", id))
        if (current.revokedAtMs != null) {
            return Outcome.err(McpFailure.conflict("token $id is already revoked"))
        }
        val successor =
            issue(
                current.accountId,
                current.principalId,
                current.grantId,
                current.label,
                nowMs,
                expiresAtMs,
                rotatedFromId = current.id,
            )
        byId[current.id] =
            if (graceMs <= 0) {
                current.copy(revokedAtMs = nowMs)
            } else {
                current.copy(expiresAtMs = minOf(current.expiresAtMs ?: Long.MAX_VALUE, nowMs + graceMs))
            }
        return Outcome.ok(successor)
    }

    fun list(
        accountId: String,
        principalId: String? = null,
    ): List<ApiTokenRecord> =
        byId.values
            .filter {
                it.accountId == accountId && (principalId == null || it.principalId == principalId)
            }.sortedBy { it.createdAtMs }

    fun inspect(id: String): ApiTokenRecord? = byId[id]

    /** Tokens unused for [idleMs] or expiring soon, for hygiene reviews. */
    fun hygieneReport(
        accountId: String,
        nowMs: Long,
        idleMs: Long,
    ): List<JsonObject> =
        list(accountId)
            .filter { it.revokedAtMs == null }
            .mapNotNull { record ->
                val issues = ArrayList<String>()
                if (record.lastUsedAtMs == null && nowMs - record.createdAtMs > idleMs) {
                    issues.add("never used")
                }
                if (record.lastUsedAtMs != null && nowMs - record.lastUsedAtMs > idleMs) {
                    issues.add("idle")
                }
                if (record.expiresAtMs == null) issues.add("no expiry")
                if (record.expiresAtMs != null && record.expiresAtMs - nowMs < idleMs) {
                    issues.add("expiring soon")
                }
                if (issues.isEmpty()) {
                    null
                } else {
                    record.toJson().with("issues", issues.toJsonArray())
                }
            }

    companion object {
        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

        /** Shape check including checksum; cheap rejection before hashing. */
        fun looksLikeToken(plaintext: String): Boolean {
            val match =
                Regex("^vsf_([a-z2-7]{32})_([0-9a-f]{6})$").matchEntire(plaintext)
                    ?: return false
            return Sha256.hex(match.groupValues[1]).take(6) == match.groupValues[2]
        }

        /** Extracts a bearer token from an Authorization header value. */
        fun fromAuthorizationHeader(header: String?): String? {
            if (header == null) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return null
            return trimmed.substring(7).trim().takeIf { it.isNotEmpty() }
        }
    }
}
