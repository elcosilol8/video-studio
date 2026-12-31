package com.rotalex.videostudio.core.engine.factory

enum class ApiKeyStatus { ACTIVE, REVOKED, EXPIRED }

data class ApiKey(
    val id: String,
    val accountId: String,
    val ownerUserId: String,
    val name: String,
    val prefix: String,
    val secretHash: String,
    val scopes: Set<Permission>,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long? = null,
    val lastUsedAtEpochSec: Long? = null,
    val useCount: Long = 0,
    val status: ApiKeyStatus = ApiKeyStatus.ACTIVE,
    val ipAllowlist: List<String> = emptyList(),
    val rateLimitPerMinute: Int = 600,
    val rotatedFromKeyId: String? = null,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.API_KEY)) { "malformed api key id" }
        require(name.isNotBlank() && name.length <= 80) { "invalid key name" }
        require(scopes.isNotEmpty()) { "api key needs at least one scope" }
        require(rateLimitPerMinute in 1..100_000) { "rate limit out of range" }
        require(ipAllowlist.all { isValidCidrOrIp(it) }) { "invalid ip allowlist entry" }
    }

    fun effectiveStatus(nowEpochSec: Long): ApiKeyStatus =
        when {
            status == ApiKeyStatus.REVOKED -> ApiKeyStatus.REVOKED
            expiresAtEpochSec != null && nowEpochSec >= expiresAtEpochSec -> ApiKeyStatus.EXPIRED
            else -> ApiKeyStatus.ACTIVE
        }

    fun matchesSecret(rawSecret: String): Boolean = constantTimeEquals(secretHash, hashSecret(rawSecret))

    fun revoke(): ApiKey = copy(status = ApiKeyStatus.REVOKED)

    fun recordUse(nowEpochSec: Long): ApiKey = copy(lastUsedAtEpochSec = nowEpochSec, useCount = useCount + 1)

    fun daysUntilExpiry(nowEpochSec: Long): Long? = expiresAtEpochSec?.let { (it - nowEpochSec) / 86_400L }

    fun isStale(
        nowEpochSec: Long,
        staleAfterDays: Long = 90,
    ): Boolean {
        val last = lastUsedAtEpochSec ?: createdAtEpochSec
        return effectiveStatus(nowEpochSec) == ApiKeyStatus.ACTIVE &&
            nowEpochSec - last > staleAfterDays * 86_400L
    }

    fun allowsIp(ip: String): Boolean {
        if (ipAllowlist.isEmpty()) return true
        return ipAllowlist.any { entry -> ipMatches(entry, ip) }
    }

    companion object {
        fun hashSecret(rawSecret: String): String = fnv1a64Hex("api-key:$rawSecret")

        fun isValidCidrOrIp(value: String): Boolean {
            val parts = value.split('/')
            if (parts.size > 2) return false
            val octets = parts[0].split('.')
            if (octets.size != 4) return false
            if (octets.any { it.toIntOrNull()?.let { n -> n in 0..255 } != true }) return false
            if (parts.size == 2) {
                val bits = parts[1].toIntOrNull() ?: return false
                if (bits !in 0..32) return false
            }
            return true
        }

        fun ipToLong(ip: String): Long? {
            val octets = ip.split('.')
            if (octets.size != 4) return null
            var result = 0L
            for (octet in octets) {
                val value = octet.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                result = (result shl 8) or value.toLong()
            }
            return result
        }

        fun ipMatches(
            entry: String,
            ip: String,
        ): Boolean {
            val target = ipToLong(ip) ?: return false
            if (!entry.contains('/')) return ipToLong(entry) == target
            val network = ipToLong(entry.substringBefore('/')) ?: return false
            val bits = entry.substringAfter('/').toIntOrNull() ?: return false
            if (bits == 0) return true
            val mask = (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
            return (network and mask) == (target and mask)
        }
    }
}

object ApiKeyService {
    /** Scope presets for common integrations; least privilege by construction. */
    val SCOPE_PRESETS: Map<String, Set<Permission>> =
        mapOf(
            "read-only" to Permission.entries.filter { it.action == Action.READ }.toSet(),
            "render-bot" to
                setOf(
                    Permission.PROJECT_READ,
                    Permission.VIDEO_READ,
                    Permission.VIDEO_CREATE,
                    Permission.VIDEO_RENDER,
                    Permission.VERSION_CREATE,
                    Permission.RENDITION_READ,
                    Permission.RENDITION_DOWNLOAD,
                ),
            "template-publisher" to
                setOf(
                    Permission.TEMPLATE_READ,
                    Permission.TEMPLATE_CREATE,
                    Permission.TEMPLATE_UPDATE,
                    Permission.TEMPLATE_PUBLISH,
                ),
            "ai-agent" to
                setOf(
                    Permission.AI_DRY_RUN,
                    Permission.AI_RUN_RECIPE,
                    Permission.PROJECT_READ,
                    Permission.VIDEO_READ,
                    Permission.VIDEO_CREATE,
                    Permission.TEMPLATE_READ,
                    Permission.QUOTA_READ,
                ),
            "analytics" to
                setOf(
                    Permission.ANALYTICS_READ,
                    Permission.ANALYTICS_EXPORT,
                    Permission.QUOTA_READ,
                ),
        )

    fun create(
        ids: IdFactory,
        rng: SeededRandom,
        account: Account,
        actor: ActorContext,
        name: String,
        scopes: Set<Permission>,
        nowEpochSec: Long,
        ttlDays: Int? = 365,
        ipAllowlist: List<String> = emptyList(),
    ): Pair<ApiKey, String> {
        FeatureGate.require(account, PlanFeature.API_ACCESS)
        Authorization.require(actor, Permission.API_KEY_CREATE, nowEpochSec = nowEpochSec)
        val actorPermissions = Authorization.effectivePermissions(actor, nowEpochSec)
        val beyond = scopes - actorPermissions
        if (beyond.isNotEmpty() && !actor.isOwner()) {
            throw FactoryException(
                FactoryErrorCode.FORBIDDEN,
                "scopes exceed your permissions: ${beyond.joinToString { it.key() }}",
            )
        }
        require(ttlDays == null || ttlDays in 1..730) { "ttl must be 1..730 days" }
        val rawSecret = "vs_" + rng.token(40)
        val key =
            ApiKey(
                id = ids.next(IdKind.API_KEY),
                accountId = account.id,
                ownerUserId = actor.userId,
                name = name,
                prefix = rawSecret.take(10),
                secretHash = ApiKey.hashSecret(rawSecret),
                scopes = scopes,
                createdAtEpochSec = nowEpochSec,
                expiresAtEpochSec = ttlDays?.let { nowEpochSec + it * 86_400L },
                ipAllowlist = ipAllowlist,
            )
        return key to rawSecret
    }

    /** Rotation keeps scopes/limits, links lineage, revokes the old key. */
    fun rotate(
        ids: IdFactory,
        rng: SeededRandom,
        old: ApiKey,
        nowEpochSec: Long,
        graceSec: Long = 0,
    ): Pair<ApiKey, ApiKey> {
        check(old.effectiveStatus(nowEpochSec) == ApiKeyStatus.ACTIVE) {
            "only active keys can be rotated"
        }
        val rawSecret = "vs_" + rng.token(40)
        val fresh =
            old.copy(
                id = ids.next(IdKind.API_KEY),
                prefix = rawSecret.take(10),
                secretHash = ApiKey.hashSecret(rawSecret),
                createdAtEpochSec = nowEpochSec,
                lastUsedAtEpochSec = null,
                useCount = 0,
                status = ApiKeyStatus.ACTIVE,
                rotatedFromKeyId = old.id,
            )
        val retired =
            if (graceSec > 0) {
                old.copy(expiresAtEpochSec = nowEpochSec + graceSec)
            } else {
                old.revoke()
            }
        return fresh to retired
    }

    data class AuthenticationResult(
        val key: ApiKey?,
        val failure: FactoryErrorCode?,
        val message: String,
    ) {
        val ok: Boolean get() = key != null
    }

    fun authenticate(
        keys: List<ApiKey>,
        rawSecret: String,
        sourceIp: String?,
        nowEpochSec: Long,
    ): AuthenticationResult {
        val candidate =
            keys.firstOrNull { it.matchesSecret(rawSecret) }
                ?: return AuthenticationResult(null, FactoryErrorCode.UNAUTHENTICATED, "unknown key")
        return when (candidate.effectiveStatus(nowEpochSec)) {
            ApiKeyStatus.REVOKED ->
                AuthenticationResult(
                    null,
                    FactoryErrorCode.TOKEN_REVOKED,
                    "key revoked",
                )
            ApiKeyStatus.EXPIRED ->
                AuthenticationResult(
                    null,
                    FactoryErrorCode.TOKEN_EXPIRED,
                    "key expired",
                )
            ApiKeyStatus.ACTIVE -> {
                if (sourceIp != null && !candidate.allowsIp(sourceIp)) {
                    AuthenticationResult(null, FactoryErrorCode.FORBIDDEN, "ip not allowlisted")
                } else {
                    AuthenticationResult(candidate.recordUse(nowEpochSec), null, "ok")
                }
            }
        }
    }

    fun expiringSoon(
        keys: List<ApiKey>,
        nowEpochSec: Long,
        withinDays: Long,
    ): List<ApiKey> =
        keys
            .filter { it.effectiveStatus(nowEpochSec) == ApiKeyStatus.ACTIVE }
            .filter { (it.daysUntilExpiry(nowEpochSec) ?: Long.MAX_VALUE) in 0..withinDays }
            .sortedBy { it.expiresAtEpochSec }
}
