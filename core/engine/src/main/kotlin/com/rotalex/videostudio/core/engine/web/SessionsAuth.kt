package com.rotalex.videostudio.core.engine.web

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Sessions, CSRF, passwords, API keys, roles (#90).
 *  Time and randomness are injected: nothing here reads a wall clock. */

enum class Role(
    val rank: Int,
) {
    VIEWER(0),
    EDITOR(1),
    ADMIN(2),
    OWNER(3),
}

enum class Permission {
    ACCOUNT_READ,
    ACCOUNT_WRITE,
    MEMBER_INVITE,
    MEMBER_REMOVE,
    BILLING_READ,
    BILLING_WRITE,
    PROJECT_READ,
    PROJECT_CREATE,
    PROJECT_WRITE,
    PROJECT_DELETE,
    VIDEO_READ,
    VIDEO_WRITE,
    VIDEO_DELETE,
    RENDER_CREATE,
    RENDER_CANCEL,
    ASSET_READ,
    ASSET_WRITE,
    ASSET_DELETE,
    TEMPLATE_READ,
    TEMPLATE_WRITE,
    PRESET_READ,
    PRESET_WRITE,
    API_KEY_MANAGE,
    AUDIT_READ,
    PUBLISH,
    ;

    companion object {
        fun forRole(role: Role): Set<Permission> =
            when (role) {
                Role.VIEWER ->
                    setOf(
                        ACCOUNT_READ,
                        PROJECT_READ,
                        VIDEO_READ,
                        ASSET_READ,
                        TEMPLATE_READ,
                        PRESET_READ,
                    )
                Role.EDITOR ->
                    forRole(Role.VIEWER) +
                        setOf(
                            PROJECT_CREATE,
                            PROJECT_WRITE,
                            VIDEO_WRITE,
                            RENDER_CREATE,
                            RENDER_CANCEL,
                            ASSET_WRITE,
                            TEMPLATE_WRITE,
                            PRESET_WRITE,
                            PUBLISH,
                        )
                Role.ADMIN ->
                    forRole(Role.EDITOR) +
                        setOf(
                            ACCOUNT_WRITE,
                            MEMBER_INVITE,
                            MEMBER_REMOVE,
                            PROJECT_DELETE,
                            VIDEO_DELETE,
                            ASSET_DELETE,
                            BILLING_READ,
                            API_KEY_MANAGE,
                            AUDIT_READ,
                        )
                Role.OWNER -> entries.toSet()
            }
    }
}

data class Membership(
    val accountId: String,
    val role: Role,
)

data class Principal(
    val userId: String,
    val email: String,
    val displayName: String,
    val memberships: List<Membership>,
    val isPlatformAdmin: Boolean = false,
    val viaApiKeyId: String? = null,
    val scopes: Set<String> = emptySet(),
) {
    fun roleIn(accountId: String): Role? = memberships.firstOrNull { it.accountId == accountId }?.role

    fun can(
        accountId: String,
        permission: Permission,
    ): Boolean {
        if (isPlatformAdmin) return true
        val role = roleIn(accountId) ?: return false
        if (viaApiKeyId != null &&
            scopes.isNotEmpty() &&
            permission.name.lowercase() !in scopes &&
            "*" !in scopes
        ) {
            return false
        }
        return permission in Permission.forRole(role)
    }

    fun require(
        accountId: String,
        permission: Permission,
    ) {
        if (roleIn(accountId) == null && !isPlatformAdmin) {
            throw Problems.notFound("account", accountId) // do not leak existence
        }
        if (!can(accountId, permission)) {
            throw Problems.forbidden("missing permission ${permission.name.lowercase()}")
        }
    }
}

object Passwords {
    const val ITERATIONS = 210_000
    const val KEY_BITS = 256

    /** PBKDF2-HMAC-SHA256 record: pbkdf2$iterations$saltB64$hashB64. Salt is injected. */
    fun hash(
        password: String,
        salt: ByteArray,
        iterations: Int = ITERATIONS,
    ): String {
        require(password.length >= 8) { "password too short" }
        require(salt.size >= 16) { "salt too short" }
        val dk = derive(password, salt, iterations)
        return "pbkdf2\$$iterations\$${SeededRandom.base64Url(salt)}\$${SeededRandom.base64Url(dk)}"
    }

    fun verify(
        password: String,
        record: String,
    ): Boolean {
        val parts = record.split('$')
        if (parts.size != 4 || parts[0] != "pbkdf2") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = SeededRandom.base64UrlDecode(parts[2]) ?: return false
        val expected = SeededRandom.base64UrlDecode(parts[3]) ?: return false
        val actual = derive(password, salt, iterations)
        return java.security.MessageDigest.isEqual(actual, expected)
    }

    fun needsRehash(
        record: String,
        iterations: Int = ITERATIONS,
    ): Boolean {
        val parts = record.split('$')
        return parts.size != 4 || (parts[1].toIntOrNull() ?: 0) < iterations
    }

    private fun derive(
        password: String,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    data class Strength(
        val score: Int,
        val issues: List<String>,
    )

    fun strength(
        password: String,
        email: String = "",
    ): Strength {
        val issues = mutableListOf<String>()
        var score = 0
        if (password.length >= 8) score++ else issues += "at least 8 characters"
        if (password.length >= 14) score++
        if (password.any { it.isLowerCase() } && password.any { it.isUpperCase() }) {
            score++
        } else {
            issues += "mix upper and lower case"
        }
        if (password.any { it.isDigit() }) score++ else issues += "add a digit"
        if (password.any { !it.isLetterOrDigit() }) score++ else issues += "add a symbol"
        if (password.lowercase() in COMMON) {
            score = 0
            issues += "too common"
        }
        if (email.isNotEmpty() && password.lowercase().contains(email.substringBefore('@').lowercase())) {
            issues += "must not contain your email name"
        }
        if (Regex("(.)\\1\\1").containsMatchIn(password)) issues += "avoid repeated characters"
        return Strength(score.coerceIn(0, 5), issues)
    }

    private val COMMON =
        setOf(
            "password",
            "12345678",
            "qwerty123",
            "letmein123",
            "admin1234",
            "videostudio",
            "password123",
            "123456789",
            "iloveyou",
            "football",
        )
}

/** Login throttling: exponential lockout per identity+address, deterministic in `nowMs`. */
class LoginThrottle(
    val maxFailures: Int = 5,
    val baseLockMs: Long = 30_000,
    val maxLockMs: Long = 3_600_000,
    val windowMs: Long = 900_000,
) {
    private data class Entry(
        var failures: Int,
        var firstFailureMs: Long,
        var lockedUntilMs: Long,
    )

    private val entries = mutableMapOf<String, Entry>()

    fun lockedForMs(
        key: String,
        nowMs: Long,
    ): Long {
        val e = entries[key] ?: return 0
        return maxOf(0, e.lockedUntilMs - nowMs)
    }

    fun recordFailure(
        key: String,
        nowMs: Long,
    ): Long {
        val e = entries.getOrPut(key) { Entry(0, nowMs, 0) }
        if (nowMs - e.firstFailureMs > windowMs) {
            e.failures = 0
            e.firstFailureMs = nowMs
        }
        e.failures++
        if (e.failures >= maxFailures) {
            val over = e.failures - maxFailures
            val lock = minOf(maxLockMs, baseLockMs shl minOf(over, 10))
            e.lockedUntilMs = nowMs + lock
            return lock
        }
        return 0
    }

    fun recordSuccess(key: String) {
        entries.remove(key)
    }

    fun failures(key: String): Int = entries[key]?.failures ?: 0

    fun prune(nowMs: Long): Int {
        val before = entries.size
        entries.entries.removeAll { nowMs - it.value.firstFailureMs > windowMs && it.value.lockedUntilMs <= nowMs }
        return before - entries.size
    }
}

data class Session(
    val id: String,
    val userId: String,
    val createdAtMs: Long,
    var lastSeenAtMs: Long,
    val absoluteExpiresAtMs: Long,
    val userAgent: String,
    val ipAddress: String,
    var csrfToken: String,
    var revoked: Boolean = false,
    val rememberMe: Boolean = false,
    var elevatedUntilMs: Long = 0,
    val authMethod: String = "password",
) {
    fun isExpired(
        nowMs: Long,
        idleTimeoutMs: Long,
    ): Boolean = revoked || nowMs >= absoluteExpiresAtMs || nowMs - lastSeenAtMs > idleTimeoutMs

    fun isElevated(nowMs: Long) = nowMs < elevatedUntilMs

    fun toJson(currentId: String? = null) =
        jsonObj {
            "id" to id.take(8)
            "createdAt" to createdAtMs
            "lastSeenAt" to lastSeenAtMs
            "expiresAt" to absoluteExpiresAtMs
            "userAgent" to userAgent
            "ip" to ipAddress
            "current" to (id == currentId)
            "rememberMe" to rememberMe
            "authMethod" to authMethod
        }
}

data class SessionConfig(
    val cookieName: String = "__Host-vs_session",
    val idleTimeoutMs: Long = 12 * 3600_000L,
    val absoluteTimeoutMs: Long = 7 * 24 * 3600_000L,
    val rememberMeTimeoutMs: Long = 30 * 24 * 3600_000L,
    val maxSessionsPerUser: Int = 10,
    val rotateAfterMs: Long = 3600_000L,
)

class SessionStore(
    val config: SessionConfig = SessionConfig(),
    private val secret: String,
) {
    private val sessions = LinkedHashMap<String, Session>()

    /** Cookie value is `id.signature`; the store only ever sees the id. */
    fun sign(id: String): String = id + "." + Cursors.hmacHex(secret, "session:$id").take(32)

    fun verifyCookie(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val dot = value.lastIndexOf('.')
        if (dot <= 0) return null
        val id = value.substring(0, dot)
        return if (ETags.constantTimeEquals(sign(id), value)) id else null
    }

    fun create(
        userId: String,
        nowMs: Long,
        rng: SeededRandom,
        userAgent: String = "",
        ipAddress: String = "",
        rememberMe: Boolean = false,
        authMethod: String = "password",
    ): Session {
        val mine =
            sessions.values
                .filter { it.userId == userId && !it.revoked }
                .sortedBy { it.lastSeenAtMs }
        if (mine.size >= config.maxSessionsPerUser) {
            mine.take(mine.size - config.maxSessionsPerUser + 1).forEach { it.revoked = true }
        }
        val ttl = if (rememberMe) config.rememberMeTimeoutMs else config.absoluteTimeoutMs
        val session =
            Session(
                rng.token("ses_", 24),
                userId,
                nowMs,
                nowMs,
                nowMs + ttl,
                userAgent.take(200),
                ipAddress,
                rng.token("csrf_", 24),
                rememberMe = rememberMe,
                authMethod = authMethod,
            )
        sessions[session.id] = session
        return session
    }

    fun resolve(
        cookieValue: String?,
        nowMs: Long,
        touch: Boolean = true,
    ): Session? {
        val id = verifyCookie(cookieValue) ?: return null
        val s = sessions[id] ?: return null
        if (s.isExpired(nowMs, config.idleTimeoutMs)) {
            sessions.remove(id)
            return null
        }
        if (touch) s.lastSeenAtMs = nowMs
        return s
    }

    /** Rotation on privilege change / age: new id + CSRF, old id dies immediately. */
    fun rotate(
        session: Session,
        nowMs: Long,
        rng: SeededRandom,
    ): Session {
        sessions.remove(session.id)
        val fresh =
            session.copy(
                id = rng.token("ses_", 24),
                lastSeenAtMs = nowMs,
                csrfToken = rng.token("csrf_", 24),
            )
        sessions[fresh.id] = fresh
        return fresh
    }

    fun needsRotation(
        session: Session,
        nowMs: Long,
    ): Boolean = nowMs - session.createdAtMs > config.rotateAfterMs

    fun revoke(id: String): Boolean = sessions.remove(id) != null

    fun revokeAllForUser(
        userId: String,
        exceptId: String? = null,
    ): Int {
        val targets = sessions.values.filter { it.userId == userId && it.id != exceptId }
        targets.forEach { sessions.remove(it.id) }
        return targets.size
    }

    fun listForUser(
        userId: String,
        nowMs: Long,
    ): List<Session> =
        sessions.values
            .filter { it.userId == userId && !it.isExpired(nowMs, config.idleTimeoutMs) }
            .sortedByDescending { it.lastSeenAtMs }

    fun prune(nowMs: Long): Int {
        val before = sessions.size
        sessions.entries.removeAll { it.value.isExpired(nowMs, config.idleTimeoutMs) }
        return before - sessions.size
    }

    fun cookieFor(
        session: Session,
        nowMs: Long,
    ): Cookie =
        Cookie(
            config.cookieName,
            sign(session.id),
            path = "/",
            maxAgeSeconds = maxOf(0, (session.absoluteExpiresAtMs - nowMs) / 1000),
            secure = true,
            httpOnly = true,
            sameSite = Cookie.SameSite.LAX,
        )

    fun clearCookie(): Cookie = Cookie(config.cookieName, "", maxAgeSeconds = 0)

    fun size() = sessions.size
}

object Csrf {
    val SAFE_METHODS = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS)

    /** Double-submit via header; API-key requests are exempt (no ambient authority). */
    fun check(
        request: HttpRequest,
        session: Session?,
    ) {
        if (request.method in SAFE_METHODS || session == null) return
        val presented =
            request.header("X-CSRF-Token")
                ?: throw Problems.forbidden("missing CSRF token", "csrf-missing")
        if (!ETags.constantTimeEquals(presented, session.csrfToken)) {
            throw Problems.forbidden("invalid CSRF token", "csrf-invalid")
        }
        val origin = request.header("Origin")
        if (origin != null) {
            val host = request.header("Host") ?: request.host
            val originHost = origin.substringAfter("://").substringBefore('/').substringBefore(':')
            if (!originHost.equals(host.substringBefore(':'), true)) {
                throw Problems.forbidden("cross-origin request rejected", "csrf-origin")
            }
        }
    }
}

data class ApiKey(
    val id: String,
    val accountId: String,
    val name: String,
    val prefix: String,
    val hashHex: String,
    val scopes: Set<String>,
    val createdAtMs: Long,
    val expiresAtMs: Long? = null,
    var lastUsedAtMs: Long? = null,
    var revoked: Boolean = false,
    val createdBy: String = "",
) {
    fun isUsable(nowMs: Long) = !revoked && (expiresAtMs == null || nowMs < expiresAtMs)

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "name" to name
            "prefix" to prefix
            "scopes" to scopes.sorted().toJsonArray()
            "createdAt" to createdAtMs
            putIf("expiresAt", expiresAtMs?.let { JsonNumber.of(it) })
            putIf("lastUsedAt", lastUsedAtMs?.let { JsonNumber.of(it) })
            "revoked" to revoked
        }
}

class ApiKeyStore {
    private val keys = LinkedHashMap<String, ApiKey>()

    /** Returns the plaintext exactly once; only its SHA-256 is stored. */
    fun mint(
        accountId: String,
        name: String,
        scopes: Set<String>,
        nowMs: Long,
        rng: SeededRandom,
        expiresAtMs: Long? = null,
        createdBy: String = "",
    ): Pair<ApiKey, String> {
        val secret = rng.token("", 32)
        val plaintext = "vsk_live_$secret"
        val key =
            ApiKey(
                rng.token("key_", 12),
                accountId,
                name,
                plaintext.take(16),
                ETags.sha256Hex(plaintext),
                scopes,
                nowMs,
                expiresAtMs,
                createdBy = createdBy,
            )
        keys[key.id] = key
        return key to plaintext
    }

    fun authenticate(
        plaintext: String?,
        nowMs: Long,
    ): ApiKey? {
        if (plaintext.isNullOrBlank() || !plaintext.startsWith("vsk_")) return null
        val hash = ETags.sha256Hex(plaintext)
        val key = keys.values.firstOrNull { ETags.constantTimeEquals(it.hashHex, hash) } ?: return null
        if (!key.isUsable(nowMs)) return null
        key.lastUsedAtMs = nowMs
        return key
    }

    fun revoke(id: String): Boolean =
        keys[id]?.let {
            it.revoked = true
            true
        } ?: false

    fun listForAccount(accountId: String): List<ApiKey> =
        keys.values.filter { it.accountId == accountId }.sortedByDescending { it.createdAtMs }

    fun get(id: String): ApiKey? = keys[id]

    companion object {
        val KNOWN_SCOPES = Permission.entries.map { it.name.lowercase() }.toSet() + "*"

        fun validateScopes(scopes: Set<String>) {
            val unknown = scopes - KNOWN_SCOPES
            if (unknown.isNotEmpty()) {
                throw Problems.validation(
                    "scopes",
                    "unknown-scope",
                    "unknown scopes: ${unknown.sorted().joinToString(", ")}",
                )
            }
        }
    }
}

/** Signed, expiring, single-purpose tokens (email verify, password reset, invites). */
class SignedTokens(
    private val secret: String,
) {
    fun mint(
        purpose: String,
        subject: String,
        nowMs: Long,
        ttlMs: Long,
        extra: String = "",
    ): String {
        val payload = listOf(purpose, subject, (nowMs + ttlMs).toString(), extra).joinToString("|")
        val body = SeededRandom.base64Url(payload.toByteArray(Charsets.UTF_8))
        return body + "." + Cursors.hmacHex(secret, "token:$body").take(32)
    }

    data class Claims(
        val purpose: String,
        val subject: String,
        val expiresAtMs: Long,
        val extra: String,
    )

    fun verify(
        token: String,
        purpose: String,
        nowMs: Long,
    ): Claims? {
        val dot = token.lastIndexOf('.')
        if (dot <= 0) return null
        val body = token.substring(0, dot)
        if (!ETags.constantTimeEquals(body + "." + Cursors.hmacHex(secret, "token:$body").take(32), token)) {
            return null
        }
        val raw = SeededRandom.base64UrlDecode(body) ?: return null
        val parts = String(raw, Charsets.UTF_8).split('|')
        if (parts.size != 4 || parts[0] != purpose) return null
        val exp = parts[2].toLongOrNull() ?: return null
        if (nowMs >= exp) return null
        return Claims(parts[0], parts[1], exp, parts[3])
    }
}

/** One-time codes for step-up auth; stored hashed, attempt-limited. */
class OneTimeCodes(
    val ttlMs: Long = 600_000,
    val maxAttempts: Int = 5,
) {
    private data class Entry(
        val hashHex: String,
        val expiresAtMs: Long,
        var attempts: Int = 0,
    )

    private val codes = mutableMapOf<String, Entry>()

    fun issue(
        subject: String,
        nowMs: Long,
        rng: SeededRandom,
    ): String {
        val code = "%06d".format(rng.nextInt(1_000_000))
        codes[subject] = Entry(ETags.sha256Hex("$subject:$code"), nowMs + ttlMs)
        return code
    }

    fun verify(
        subject: String,
        code: String,
        nowMs: Long,
    ): Boolean {
        val e = codes[subject] ?: return false
        if (nowMs >= e.expiresAtMs || e.attempts >= maxAttempts) {
            codes.remove(subject)
            return false
        }
        e.attempts++
        val ok = ETags.constantTimeEquals(e.hashHex, ETags.sha256Hex("$subject:$code"))
        if (ok) codes.remove(subject)
        return ok
    }
}
