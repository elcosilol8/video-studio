package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SessionsAuditTest {
    private val signer = TokenSigner("key-1", ByteArray(32) { 11 })
    private val now = 1_700_000_000_000L

    @Test
    fun issueAndVerify() {
        val manager = SessionManager(signer)
        val pair =
            manager.startSession(
                "user-1",
                "acc-1",
                PrincipalKind.USER,
                setOf("project.view"),
                "sess-1",
                "fam-1",
                "tok-a",
                "tok-r",
                now,
            )
        val verified = manager.verifyAccess(pair.accessToken, now + 1000)
        assertTrue(verified is TokenVerification.Valid)
        val claims = (verified as TokenVerification.Valid).claims
        assertEquals("user-1", claims.subjectId)
        assertTrue(claims.hasScope("project.view"))
        assertFalse(claims.hasScope("project.edit"))
    }

    @Test
    fun tamperedTokenRejected() {
        val manager = SessionManager(signer)
        val pair = manager.startSession("user-1", "acc-1", PrincipalKind.USER, setOf("x"), "s", "f", "a", "r", now)
        val parts = pair.accessToken.split('.')
        val forged = parts[0] + "." + parts[1] + "." + ByteArray(32) { 0 }.toBase64Url()
        val result = manager.verifyAccess(forged, now)
        assertTrue(result is TokenVerification.Invalid)
        assertEquals(TokenRejection.BAD_SIGNATURE, (result as TokenVerification.Invalid).reason)
        assertTrue(manager.verifyAccess("not-a-token", now) is TokenVerification.Invalid)
    }

    @Test
    fun expiredAndFutureTokens() {
        val manager = SessionManager(signer, accessTtlMs = 60_000, refreshTtlMs = 3_600_000)
        val pair = manager.startSession("u", "acc", PrincipalKind.USER, setOf("x"), "s", "f", "a", "r", now)
        val expired = manager.verifyAccess(pair.accessToken, now + 120_000)
        assertEquals(TokenRejection.EXPIRED, (expired as TokenVerification.Invalid).reason)
        val future = manager.verifyAccess(pair.accessToken, now - 120_000)
        assertEquals(TokenRejection.NOT_YET_VALID, (future as TokenVerification.Invalid).reason)
    }

    @Test
    fun refreshRotationAndReuseDetection() {
        val manager = SessionManager(signer)
        val pair = manager.startSession("u", "acc", PrincipalKind.USER, setOf("project.view"), "sess", "fam", "a1", "r1", now)
        val rotated = manager.refresh(pair.refreshToken, "a2", "r2", now + 1000)
        assertTrue(rotated is RefreshOutcome.Rotated)
        val newPair = (rotated as RefreshOutcome.Rotated).pair
        assertEquals("fam", newPair.accessClaims.familyId)
        assertTrue(manager.verifyAccess(newPair.accessToken, now + 2000) is TokenVerification.Valid)
        val reuse = manager.refresh(pair.refreshToken, "a3", "r3", now + 3000)
        assertTrue(reuse is RefreshOutcome.Rejected)
        assertEquals(TokenRejection.REUSED, (reuse as RefreshOutcome.Rejected).reason)
        assertTrue(manager.verifyAccess(newPair.accessToken, now + 4000) is TokenVerification.Invalid)
    }

    @Test
    fun accessTokenCannotRefresh() {
        val manager = SessionManager(signer)
        val pair = manager.startSession("u", "acc", PrincipalKind.USER, setOf("x"), "s", "f", "a", "r", now)
        val outcome = manager.refresh(pair.accessToken, "a2", "r2", now)
        assertTrue(outcome is RefreshOutcome.Rejected)
    }

    @Test
    fun logoutRevokesSession() {
        val manager = SessionManager(signer)
        val pair = manager.startSession("u", "acc", PrincipalKind.USER, setOf("x"), "sess-9", "fam", "a", "r", now)
        manager.logout("sess-9")
        assertTrue(manager.verifyAccess(pair.accessToken, now) is TokenVerification.Invalid)
        assertTrue(manager.refresh(pair.refreshToken, "a2", "r2", now) is RefreshOutcome.Rejected)
    }

    @Test
    fun sessionHygiene() {
        val sessions =
            listOf(
                DeviceSession("s1", "u", "phone", now - 10_000, now - 1000, "ip1", "ua1"),
                DeviceSession("s2", "u", "laptop", now - 10_000, now - 9_000, "ip2", "ua2"),
                DeviceSession("s3", "u", "tablet", now - 10_000, now - 500, "ip1", "ua1"),
            )
        assertEquals(listOf("s2"), SessionHygiene.excessSessions(sessions, keep = 2).map { it.sessionId })
        assertEquals(1, SessionHygiene.prunable(sessions, now, maxIdleMs = 5_000, maxAgeMs = 100_000).size)
        assertTrue(SessionHygiene.fingerprintChanged(sessions[0], "other", "ua1"))
        assertFalse(SessionHygiene.fingerprintChanged(sessions[0], "ip1", "ua1"))
    }

    @Test
    fun auditChainVerifiesAndDetectsTamper() {
        val chain = AuditChain()
        chain.append("auth.login.success", "user-1", PrincipalKind.USER, "acc-1", "account", "acc-1", now)
        chain.append("project.created", "user-1", PrincipalKind.USER, "acc-1", "project", "p1", now + 1000)
        chain.append("video.published", "agent-1", PrincipalKind.AI_AGENT, "acc-1", "video", "v1", now + 2000)
        assertTrue(chain.verify().intact)
        assertEquals(3, chain.verify().entriesChecked)
        val tampered = chain.entries().toMutableList()
        tampered[1] = tampered[1].copy(actorId = "mallory")
        val verification = AuditChain.verifyEntries(tampered)
        assertFalse(verification.intact)
        assertEquals(1, verification.firstBrokenIndex)
        val restored = AuditChain.restore(chain.entries())
        assertEquals(chain.headHashHex(), restored.headHashHex())
    }

    @Test
    fun auditRejectsSecretsAndBackwardsClock() {
        val chain = AuditChain()
        chain.append("auth.login.success", "u", PrincipalKind.USER, "acc", "account", "acc", now)
        assertThrows(PlatformException::class.java) {
            chain.append("auth.login.success", "u", PrincipalKind.USER, "acc", "account", "acc", now + 1, mapOf("password" to "x"))
        }
        assertThrows(PlatformException::class.java) {
            chain.append("auth.login.success", "u", PrincipalKind.USER, "acc", "account", "acc", now - 1)
        }
        assertThrows(PlatformException::class.java) {
            chain.append("unknown.event", "u", PrincipalKind.USER, "acc", "account", "acc", now + 1)
        }
        assertTrue(isSecretKey("api_key"))
        assertFalse(isSecretKey("project_id"))
    }

    @Test
    fun auditQueriesAndRetention() {
        val chain = AuditChain()
        chain.append("auth.login.failure", "u", PrincipalKind.USER, "acc-1", "account", "acc-1", now)
        chain.append("auth.login.failure", "u", PrincipalKind.USER, "acc-2", "account", "acc-2", now + 1)
        chain.append("backup.created", "u", PrincipalKind.USER, "acc-1", "backup", "b1", now + 2)
        assertEquals(2, chain.forAccount("acc-1").size)
        assertEquals(2, chain.ofType("auth.login.failure").size)
        assertEquals(2, chain.countByType()["auth.login.failure"])
        assertFalse(auditEntryExpired(chain.entries()[0], now + 1000))
        assertTrue(auditEntryExpired(chain.entries()[0], now + 400L * 24 * 3600 * 1000))
    }
}
