package com.rotalex.videostudio.core.engine.factory

enum class SessionKind { WEB, ANDROID, CLI, MCP, API }

data class UserSession(
    val id: String,
    val userId: String,
    val accountId: String?,
    val kind: SessionKind,
    val tokenHash: String,
    val refreshTokenHash: String,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long,
    val lastSeenAtEpochSec: Long,
    val deviceLabel: String = "",
    val ipAddress: String? = null,
    val revoked: Boolean = false,
    val elevatedUntilEpochSec: Long? = null,
    val rotationCount: Int = 0,
) {
    init {
        require(expiresAtEpochSec > createdAtEpochSec) { "session must expire later" }
    }

    fun isActive(nowEpochSec: Long): Boolean = !revoked && nowEpochSec < expiresAtEpochSec

    fun isElevated(nowEpochSec: Long): Boolean = isActive(nowEpochSec) && (elevatedUntilEpochSec ?: 0L) > nowEpochSec

    fun touch(nowEpochSec: Long): UserSession = copy(lastSeenAtEpochSec = nowEpochSec)

    fun elevate(
        nowEpochSec: Long,
        minutes: Long = 15,
    ): UserSession {
        check(isActive(nowEpochSec)) { "cannot elevate an inactive session" }
        return copy(elevatedUntilEpochSec = nowEpochSec + minutes * 60)
    }

    fun revoke(): UserSession = copy(revoked = true)

    fun matchesToken(rawToken: String): Boolean = constantTimeEquals(tokenHash, hashToken(rawToken))

    fun matchesRefresh(rawToken: String): Boolean = constantTimeEquals(refreshTokenHash, hashToken(rawToken))

    companion object {
        fun hashToken(rawToken: String): String = fnv1a64Hex("session:$rawToken")

        fun ttlFor(kind: SessionKind): Long =
            when (kind) {
                SessionKind.WEB -> 30 * 86_400L
                SessionKind.ANDROID -> 90 * 86_400L
                SessionKind.CLI -> 30 * 86_400L
                SessionKind.MCP -> 7 * 86_400L
                SessionKind.API -> 365 * 86_400L
            }
    }
}

object SessionService {
    data class IssuedSession(
        val session: UserSession,
        val rawToken: String,
        val rawRefreshToken: String,
    )

    fun issue(
        ids: IdFactory,
        rng: SeededRandom,
        userId: String,
        accountId: String?,
        kind: SessionKind,
        nowEpochSec: Long,
        deviceLabel: String = "",
        ipAddress: String? = null,
    ): IssuedSession {
        val rawToken = rng.token(40)
        val rawRefresh = rng.token(40)
        val session =
            UserSession(
                id = ids.next(IdKind.GRANT),
                userId = userId,
                accountId = accountId,
                kind = kind,
                tokenHash = UserSession.hashToken(rawToken),
                refreshTokenHash = UserSession.hashToken(rawRefresh),
                createdAtEpochSec = nowEpochSec,
                expiresAtEpochSec = nowEpochSec + UserSession.ttlFor(kind),
                lastSeenAtEpochSec = nowEpochSec,
                deviceLabel = deviceLabel,
                ipAddress = ipAddress,
            )
        return IssuedSession(session, rawToken, rawRefresh)
    }

    /** Refresh rotation: old refresh token dies, session extends. */
    fun rotate(
        session: UserSession,
        rawRefreshToken: String,
        rng: SeededRandom,
        nowEpochSec: Long,
    ): IssuedSession {
        if (!session.isActive(nowEpochSec)) {
            throw FactoryException(
                FactoryErrorCode.TOKEN_EXPIRED,
                "session expired or revoked",
            )
        }
        if (!session.matchesRefresh(rawRefreshToken)) {
            // Reuse of an old refresh token signals theft: revoke everything.
            throw FactoryException(
                FactoryErrorCode.TOKEN_REVOKED,
                "refresh token reuse detected; session must be revoked",
            )
        }
        val rawToken = rng.token(40)
        val rawRefresh = rng.token(40)
        val rotated =
            session.copy(
                tokenHash = UserSession.hashToken(rawToken),
                refreshTokenHash = UserSession.hashToken(rawRefresh),
                expiresAtEpochSec = nowEpochSec + UserSession.ttlFor(session.kind),
                lastSeenAtEpochSec = nowEpochSec,
                rotationCount = session.rotationCount + 1,
            )
        return IssuedSession(rotated, rawToken, rawRefresh)
    }

    fun activeSessions(
        sessions: List<UserSession>,
        userId: String,
        nowEpochSec: Long,
    ): List<UserSession> =
        sessions
            .filter { it.userId == userId && it.isActive(nowEpochSec) }
            .sortedByDescending { it.lastSeenAtEpochSec }

    /** Enforces a per-user session cap, revoking the oldest beyond it. */
    fun enforceCap(
        sessions: List<UserSession>,
        userId: String,
        maxSessions: Int,
        nowEpochSec: Long,
    ): List<UserSession> {
        require(maxSessions >= 1) { "cap must be positive" }
        val active = activeSessions(sessions, userId, nowEpochSec)
        if (active.size <= maxSessions) return sessions
        val toRevoke = active.drop(maxSessions).map { it.id }.toSet()
        return sessions.map {
            if (it.id in toRevoke) it.revoke() else it
        }
    }
}

/** Login attempt throttling with progressive lockout. */
class LoginGuard(
    private val maxAttempts: Int = 5,
    private val windowSec: Long = 900,
    private val lockoutSec: Long = 900,
) {
    private data class State(
        val failures: MutableList<Long> = mutableListOf(),
        var lockedUntilEpochSec: Long = 0L,
    )

    private val states = mutableMapOf<String, State>()

    data class Decision(
        val allowed: Boolean,
        val retryAfterSec: Long,
    )

    fun check(
        key: String,
        nowEpochSec: Long,
    ): Decision {
        val state = states[key] ?: return Decision(true, 0)
        return if (nowEpochSec < state.lockedUntilEpochSec) {
            Decision(false, state.lockedUntilEpochSec - nowEpochSec)
        } else {
            Decision(true, 0)
        }
    }

    fun recordFailure(
        key: String,
        nowEpochSec: Long,
    ): Decision {
        val state = states.getOrPut(key) { State() }
        state.failures.removeAll { it <= nowEpochSec - windowSec }
        state.failures += nowEpochSec
        if (state.failures.size >= maxAttempts) {
            val lockouts = state.failures.size / maxAttempts
            state.lockedUntilEpochSec =
                nowEpochSec + lockoutSec * (1L shl minOf(lockouts - 1, 4))
            return Decision(false, state.lockedUntilEpochSec - nowEpochSec)
        }
        return Decision(true, 0)
    }

    fun recordSuccess(key: String) {
        states.remove(key)
    }

    fun failuresInWindow(
        key: String,
        nowEpochSec: Long,
    ): Int = states[key]?.failures?.count { it > nowEpochSec - windowSec } ?: 0
}
