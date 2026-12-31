package com.rotalex.videostudio.core.engine.factory

enum class ShareAccessLevel { VIEW, COMMENT, EDIT }

data class ShareLink(
    val id: String,
    val accountId: String,
    val resourceKind: String,
    val resourceId: String,
    val tokenHash: String,
    val accessLevel: ShareAccessLevel = ShareAccessLevel.VIEW,
    val createdByUserId: String,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long? = null,
    val maxUses: Int? = null,
    val useCount: Int = 0,
    val revoked: Boolean = false,
    val passwordHash: String? = null,
    val allowDownload: Boolean = false,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.SHARE_LINK)) { "malformed share link id" }
        require(resourceKind in setOf("video", "project", "collection", "template")) {
            "unsupported share resource kind"
        }
        require(maxUses == null || maxUses > 0) { "max uses must be positive" }
        require(useCount >= 0) { "use count must not be negative" }
    }

    fun isUsable(nowEpochSec: Long): Boolean =
        !revoked &&
            (expiresAtEpochSec == null || nowEpochSec < expiresAtEpochSec) &&
            (maxUses == null || useCount < maxUses)

    fun matchesToken(rawToken: String): Boolean = constantTimeEquals(tokenHash, hashToken(rawToken))

    fun checkPassword(rawPassword: String?): Boolean =
        passwordHash == null ||
            (
                rawPassword != null &&
                    constantTimeEquals(passwordHash, hashPassword(rawPassword))
            )

    fun recordUse(): ShareLink = copy(useCount = useCount + 1)

    fun revoke(): ShareLink = copy(revoked = true)

    companion object {
        fun hashToken(rawToken: String): String = fnv1a64Hex("share:$rawToken")

        fun hashPassword(rawPassword: String): String = fnv1a64Hex("share-pw:$rawPassword")
    }
}

data class ResourceGrant(
    val id: String,
    val accountId: String,
    val resourceKind: String,
    val resourceId: String,
    val granteeUserId: String? = null,
    val granteeEmail: String? = null,
    val accessLevel: ShareAccessLevel,
    val grantedByUserId: String,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long? = null,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.GRANT)) { "malformed grant id" }
        require((granteeUserId == null) != (granteeEmail == null)) {
            "exactly one grantee identity required"
        }
        require(granteeEmail == null || TextRules.isEmail(granteeEmail)) {
            "invalid grantee email"
        }
    }

    fun isActive(nowEpochSec: Long): Boolean = expiresAtEpochSec == null || nowEpochSec < expiresAtEpochSec

    fun matches(
        userId: String?,
        email: String?,
    ): Boolean =
        (granteeUserId != null && granteeUserId == userId) ||
            (
                granteeEmail != null &&
                    email != null &&
                    TextRules.normalizeEmail(granteeEmail) == TextRules.normalizeEmail(email)
            )
}

object SharingService {
    fun createLink(
        ids: IdFactory,
        rng: SeededRandom,
        account: Account,
        actor: ActorContext,
        resourceKind: String,
        resourceId: String,
        accessLevel: ShareAccessLevel,
        nowEpochSec: Long,
        ttlDays: Int? = 30,
        maxUses: Int? = null,
        password: String? = null,
        allowDownload: Boolean = false,
    ): Pair<ShareLink, String> {
        if (!account.settings.allowPublicShareLinks) {
            throw FactoryException(
                FactoryErrorCode.FORBIDDEN,
                "public share links are disabled for this account",
            )
        }
        Authorization.require(
            actor,
            Permission.SHARE_CREATE_LINK,
            nowEpochSec = nowEpochSec,
        )
        require(ttlDays == null || ttlDays in 1..365) { "ttl must be 1..365 days" }
        val rawToken = rng.token(32)
        val link =
            ShareLink(
                id = ids.next(IdKind.SHARE_LINK),
                accountId = account.id,
                resourceKind = resourceKind,
                resourceId = resourceId,
                tokenHash = ShareLink.hashToken(rawToken),
                accessLevel = accessLevel,
                createdByUserId = actor.userId,
                createdAtEpochSec = nowEpochSec,
                expiresAtEpochSec = ttlDays?.let { nowEpochSec + it * 86_400L },
                maxUses = maxUses,
                passwordHash = password?.let { ShareLink.hashPassword(it) },
                allowDownload = allowDownload,
            )
        return link to rawToken
    }

    data class AccessDecision(
        val allowed: Boolean,
        val level: ShareAccessLevel?,
        val reason: String,
    )

    /** Resolves access from membership, explicit grants and share links. */
    fun resolveAccess(
        actor: ActorContext?,
        grants: List<ResourceGrant>,
        link: ShareLink?,
        resourceKind: String,
        resourceId: String,
        userEmail: String?,
        password: String?,
        nowEpochSec: Long,
    ): AccessDecision {
        if (actor != null && actor.isMember()) {
            val level =
                when {
                    actor.role!!.power >= Role.EDITOR.power -> ShareAccessLevel.EDIT
                    actor.role == Role.REVIEWER -> ShareAccessLevel.COMMENT
                    else -> ShareAccessLevel.VIEW
                }
            return AccessDecision(true, level, "account member (${actor.role})")
        }
        val grant =
            grants.firstOrNull {
                it.resourceKind == resourceKind &&
                    it.resourceId == resourceId &&
                    it.isActive(nowEpochSec) &&
                    it.matches(actor?.userId, userEmail)
            }
        if (grant != null) {
            return AccessDecision(true, grant.accessLevel, "explicit grant")
        }
        if (link != null &&
            link.resourceKind == resourceKind &&
            link.resourceId == resourceId
        ) {
            if (!link.isUsable(nowEpochSec)) {
                return AccessDecision(false, null, "share link expired or exhausted")
            }
            if (!link.checkPassword(password)) {
                return AccessDecision(false, null, "share link password required")
            }
            return AccessDecision(true, link.accessLevel, "share link")
        }
        return AccessDecision(false, null, "no access path")
    }

    fun expiringLinks(
        links: List<ShareLink>,
        nowEpochSec: Long,
        withinDays: Long,
    ): List<ShareLink> =
        links
            .filter { it.isUsable(nowEpochSec) && it.expiresAtEpochSec != null }
            .filter { it.expiresAtEpochSec!! - nowEpochSec <= withinDays * 86_400L }
            .sortedBy { it.expiresAtEpochSec }
}
