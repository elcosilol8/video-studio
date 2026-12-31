package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — signed session/API tokens with revocation and refresh rotation.
 *
 * Tokens are compact `v1.<payload>.<tag>` strings: the payload is canonical
 * length-prefixed fields (see [canonicalFields]) base64url-encoded, the tag
 * is HMAC-SHA256 over the payload bytes. Verification is constant-time,
 * expiry uses an injected clock value, and refresh-token reuse (presenting
 * an already-rotated token) revokes the whole family — the standard
 * OAuth refresh-rotation theft response.
 */

/** Claims carried by a signed token. Times are epoch milliseconds. */
public data class TokenClaims(
    public val tokenId: String,
    public val subjectId: String,
    public val accountId: String,
    public val kind: PrincipalKind,
    public val scopes: Set<String>,
    public val issuedAtMs: Long,
    public val expiresAtMs: Long,
    public val familyId: String,
    public val sessionId: String,
) {
    init {
        platformRequire(tokenId.isNotBlank(), "token.id", "token id must not be blank")
        platformRequire(subjectId.isNotBlank(), "token.subject", "subject must not be blank")
        platformRequire(expiresAtMs > issuedAtMs, "token.expiry", "expiry must be after issue time")
        platformRequire(scopes.all { it.isNotBlank() && !it.contains(',') }, "token.scope", "scopes must not contain commas")
    }

    public fun isExpiredAt(nowMs: Long): Boolean = nowMs >= expiresAtMs

    public fun remainingMs(nowMs: Long): Long = maxOf(0L, expiresAtMs - nowMs)

    public fun hasScope(scope: String): Boolean = scope in scopes || "*" in scopes
}

/** Why a token was rejected; surfaced to clients without leaking internals. */
public enum class TokenRejection {
    MALFORMED,
    BAD_SIGNATURE,
    EXPIRED,
    NOT_YET_VALID,
    REVOKED,
    FAMILY_REVOKED,
    REUSED,
    UNKNOWN_KEY,
}

/** Result of verifying a token: claims, or a rejection reason. */
public sealed interface TokenVerification {
    public data class Valid(
        public val claims: TokenClaims,
    ) : TokenVerification

    public data class Invalid(
        public val reason: TokenRejection,
        public val detail: String,
    ) : TokenVerification
}

/** Issues and verifies HMAC-signed tokens under a named key. */
public class TokenSigner(
    private val keyId: String,
    private val key: ByteArray,
    private val clockSkewMs: Long = 30_000L,
) {
    init {
        PlatformIds.requireValid(keyId, "token key")
        platformRequire(key.size >= 32, "token.key", "token signing key must be at least 32 bytes")
        platformRequire(clockSkewMs >= 0, "token.skew", "clock skew must not be negative")
    }

    /** Serializes and signs [claims]. */
    public fun issue(claims: TokenClaims): String {
        val payload =
            canonicalFields(
                keyId,
                claims.tokenId,
                claims.subjectId,
                claims.accountId,
                claims.kind.name,
                claims.scopes.sorted().joinToString(","),
                claims.issuedAtMs.toString(),
                claims.expiresAtMs.toString(),
                claims.familyId,
                claims.sessionId,
            )
        val tag = hmacSha256(key, payload)
        return "v1.${payload.toBase64Url()}.${tag.toBase64Url()}"
    }

    /** Parses and verifies [token] at [nowMs] (signature, then time window). */
    public fun verify(
        token: String,
        nowMs: Long,
    ): TokenVerification {
        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != "v1") {
            return TokenVerification.Invalid(TokenRejection.MALFORMED, "expected v1.<payload>.<tag>")
        }
        val payload =
            try {
                base64UrlToBytes(parts[1])
            } catch (failure: PlatformException) {
                return TokenVerification.Invalid(TokenRejection.MALFORMED, "payload is not base64url")
            }
        val tag =
            try {
                base64UrlToBytes(parts[2])
            } catch (failure: PlatformException) {
                return TokenVerification.Invalid(TokenRejection.MALFORMED, "tag is not base64url")
            }
        if (!hmacSha256Verify(key, payload, tag)) {
            return TokenVerification.Invalid(TokenRejection.BAD_SIGNATURE, "signature mismatch")
        }
        val fields =
            try {
                decodeCanonicalFields(payload, FIELD_COUNT)
            } catch (failure: PlatformException) {
                return TokenVerification.Invalid(TokenRejection.MALFORMED, failure.message ?: "bad payload")
            }
        if (fields[0] != keyId) {
            return TokenVerification.Invalid(TokenRejection.UNKNOWN_KEY, "token was signed with another key")
        }
        val kind =
            PrincipalKind.entries.firstOrNull { it.name == fields[4] }
                ?: return TokenVerification.Invalid(TokenRejection.MALFORMED, "unknown principal kind")
        val issuedAt =
            fields[6].toLongOrNull()
                ?: return TokenVerification.Invalid(TokenRejection.MALFORMED, "bad issued-at")
        val expiresAt =
            fields[7].toLongOrNull()
                ?: return TokenVerification.Invalid(TokenRejection.MALFORMED, "bad expires-at")
        val claims =
            try {
                TokenClaims(
                    tokenId = fields[1],
                    subjectId = fields[2],
                    accountId = fields[3],
                    kind = kind,
                    scopes = if (fields[5].isEmpty()) emptySet() else fields[5].split(',').toSet(),
                    issuedAtMs = issuedAt,
                    expiresAtMs = expiresAt,
                    familyId = fields[8],
                    sessionId = fields[9],
                )
            } catch (failure: PlatformException) {
                return TokenVerification.Invalid(TokenRejection.MALFORMED, failure.message ?: "bad claims")
            }
        if (nowMs + clockSkewMs < claims.issuedAtMs) {
            return TokenVerification.Invalid(TokenRejection.NOT_YET_VALID, "token issued in the future")
        }
        if (nowMs - clockSkewMs >= claims.expiresAtMs) {
            return TokenVerification.Invalid(TokenRejection.EXPIRED, "token expired")
        }
        return TokenVerification.Valid(claims)
    }

    public companion object {
        public const val FIELD_COUNT: Int = 10
    }
}

/** Inverse of [canonicalFields] for an exact field count. */
public fun decodeCanonicalFields(
    bytes: ByteArray,
    expectedFields: Int,
): List<String> {
    val fields = ArrayList<String>(expectedFields)
    var offset = 0
    repeat(expectedFields) {
        platformRequire(offset + 4 <= bytes.size, "canonical.truncated", "missing length prefix at $offset")
        val length =
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
        offset += 4
        platformRequire(length >= 0 && offset + length <= bytes.size, "canonical.truncated", "field overruns payload")
        fields.add(bytes.copyOfRange(offset, offset + length).decodeToString())
        offset += length
    }
    platformRequire(offset == bytes.size, "canonical.trailing", "trailing bytes after $expectedFields fields")
    return fields
}

/** Revocation state: individual tokens, whole families and whole sessions. */
public class RevocationList {
    private val revokedTokens = HashSet<String>()
    private val revokedFamilies = HashSet<String>()
    private val revokedSessions = HashSet<String>()
    private val rotatedTokens = HashSet<String>()

    public fun revokeToken(tokenId: String) {
        revokedTokens.add(tokenId)
    }

    public fun revokeFamily(familyId: String) {
        revokedFamilies.add(familyId)
    }

    public fun revokeSession(sessionId: String) {
        revokedSessions.add(sessionId)
    }

    public fun markRotated(tokenId: String) {
        rotatedTokens.add(tokenId)
    }

    public fun isRevoked(claims: TokenClaims): Boolean =
        claims.tokenId in revokedTokens || claims.familyId in revokedFamilies || claims.sessionId in revokedSessions

    public fun wasRotated(tokenId: String): Boolean = tokenId in rotatedTokens

    public fun counts(): Map<String, Int> =
        mapOf(
            "tokens" to revokedTokens.size,
            "families" to revokedFamilies.size,
            "sessions" to revokedSessions.size,
            "rotated" to rotatedTokens.size,
        )
}

/** Access+refresh pair issued together; refresh lives longer and rotates. */
public data class TokenPair(
    public val accessToken: String,
    public val refreshToken: String,
    public val accessClaims: TokenClaims,
    public val refreshClaims: TokenClaims,
)

/** Outcome of a refresh attempt. */
public sealed interface RefreshOutcome {
    public data class Rotated(
        public val pair: TokenPair,
    ) : RefreshOutcome

    public data class Rejected(
        public val reason: TokenRejection,
        public val detail: String,
    ) : RefreshOutcome
}

/**
 * Session manager: issues token pairs, rotates refresh tokens and detects
 * reuse. IDs are supplied by the caller (UUIDs in production, fixed strings
 * in tests) so behavior stays deterministic.
 */
public class SessionManager(
    private val signer: TokenSigner,
    private val revocations: RevocationList = RevocationList(),
    public val accessTtlMs: Long = 15 * 60 * 1000L,
    public val refreshTtlMs: Long = 30L * 24 * 60 * 60 * 1000,
) {
    init {
        platformRequire(accessTtlMs > 0, "session.ttl", "access TTL must be positive")
        platformRequire(refreshTtlMs > accessTtlMs, "session.ttl", "refresh TTL must exceed access TTL")
    }

    /** Starts a session: new family, access token plus refresh token. */
    public fun startSession(
        subjectId: String,
        accountId: String,
        kind: PrincipalKind,
        scopes: Set<String>,
        sessionId: String,
        familyId: String,
        accessTokenId: String,
        refreshTokenId: String,
        nowMs: Long,
    ): TokenPair {
        val access =
            TokenClaims(
                accessTokenId,
                subjectId,
                accountId,
                kind,
                scopes,
                nowMs,
                nowMs + accessTtlMs,
                familyId,
                sessionId,
            )
        val refresh =
            TokenClaims(
                refreshTokenId,
                subjectId,
                accountId,
                kind,
                scopes + REFRESH_SCOPE,
                nowMs,
                nowMs + refreshTtlMs,
                familyId,
                sessionId,
            )
        return TokenPair(signer.issue(access), signer.issue(refresh), access, refresh)
    }

    /** Verifies an access token including revocation state. */
    public fun verifyAccess(
        token: String,
        nowMs: Long,
    ): TokenVerification {
        val result = signer.verify(token, nowMs)
        if (result is TokenVerification.Valid) {
            if (result.claims.hasScope(REFRESH_SCOPE) && REFRESH_SCOPE !in result.claims.scopes) {
                return TokenVerification.Invalid(TokenRejection.MALFORMED, "wildcard scope on access token")
            }
            if (revocations.isRevoked(result.claims)) {
                return TokenVerification.Invalid(TokenRejection.REVOKED, "token/session/family revoked")
            }
        }
        return result
    }

    /**
     * Rotates [refreshToken]: the presented token is burned and a fresh pair
     * in the same family/session is issued. Presenting a burned token again
     * is treated as theft: the whole family is revoked.
     */
    public fun refresh(
        refreshToken: String,
        newAccessTokenId: String,
        newRefreshTokenId: String,
        nowMs: Long,
    ): RefreshOutcome {
        val result = signer.verify(refreshToken, nowMs)
        if (result is TokenVerification.Invalid) {
            return RefreshOutcome.Rejected(result.reason, result.detail)
        }
        val claims = (result as TokenVerification.Valid).claims
        if (REFRESH_SCOPE !in claims.scopes) {
            return RefreshOutcome.Rejected(TokenRejection.MALFORMED, "not a refresh token")
        }
        if (revocations.wasRotated(claims.tokenId)) {
            revocations.revokeFamily(claims.familyId)
            return RefreshOutcome.Rejected(TokenRejection.REUSED, "refresh token reuse; family revoked")
        }
        if (revocations.isRevoked(claims)) {
            return RefreshOutcome.Rejected(TokenRejection.REVOKED, "refresh token revoked")
        }
        revocations.markRotated(claims.tokenId)
        val scopes = claims.scopes - REFRESH_SCOPE
        val pair =
            startSession(
                subjectId = claims.subjectId,
                accountId = claims.accountId,
                kind = claims.kind,
                scopes = scopes,
                sessionId = claims.sessionId,
                familyId = claims.familyId,
                accessTokenId = newAccessTokenId,
                refreshTokenId = newRefreshTokenId,
                nowMs = nowMs,
            )
        return RefreshOutcome.Rotated(pair)
    }

    /** Logs out: revokes the session so both token kinds die immediately. */
    public fun logout(sessionId: String) {
        revocations.revokeSession(sessionId)
    }

    /** Revokes every token of a family (password change, theft response). */
    public fun revokeFamily(familyId: String) {
        revocations.revokeFamily(familyId)
    }

    public fun revocationCounts(): Map<String, Int> = revocations.counts()

    public companion object {
        public const val REFRESH_SCOPE: String = "session.refresh"
    }
}

/** A login session as shown in "your devices" UI. */
public data class DeviceSession(
    public val sessionId: String,
    public val subjectId: String,
    public val deviceLabel: String,
    public val createdAtMs: Long,
    public val lastSeenAtMs: Long,
    public val ipHash: String,
    public val userAgentHash: String,
) {
    init {
        platformRequire(lastSeenAtMs >= createdAtMs, "session.times", "last seen before creation")
    }

    public fun idleMs(nowMs: Long): Long = maxOf(0L, nowMs - lastSeenAtMs)

    public fun ageMs(nowMs: Long): Long = maxOf(0L, nowMs - createdAtMs)

    public fun isStale(
        nowMs: Long,
        maxIdleMs: Long,
    ): Boolean = idleMs(nowMs) > maxIdleMs

    public fun touched(nowMs: Long): DeviceSession = copy(lastSeenAtMs = maxOf(lastSeenAtMs, nowMs))
}

/** Session hygiene: which sessions to prune, and suspicious-change flags. */
public object SessionHygiene {
    /** Sessions idle longer than [maxIdleMs] or older than [maxAgeMs]. */
    public fun prunable(
        sessions: List<DeviceSession>,
        nowMs: Long,
        maxIdleMs: Long,
        maxAgeMs: Long,
    ): List<DeviceSession> = sessions.filter { it.isStale(nowMs, maxIdleMs) || it.ageMs(nowMs) > maxAgeMs }

    /** True when a session suddenly appears from a new network/device fingerprint. */
    public fun fingerprintChanged(
        before: DeviceSession,
        ipHash: String,
        userAgentHash: String,
    ): Boolean = before.ipHash != ipHash || before.userAgentHash != userAgentHash

    /** Keeps the [keep] most recently seen sessions per subject, returns the rest. */
    public fun excessSessions(
        sessions: List<DeviceSession>,
        keep: Int,
    ): List<DeviceSession> {
        platformRequire(keep >= 0, "session.keep", "keep must not be negative")
        return sessions.groupBy { it.subjectId }.values.flatMap { group ->
            group.sortedByDescending { it.lastSeenAtMs }.drop(keep)
        }
    }
}
