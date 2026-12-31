package com.rotalex.videostudio.core.engine.collab

/**
 * Share links and invite tokens. Tokens are stored only as SHA-256 hashes;
 * the raw token is returned once at creation. Scopes limit what a link
 * holder may do, links expire and can be revoked, uses can be capped.
 */

enum class ShareScope(
    val role: Role,
) {
    VIEW(Role.VIEWER),
    COMMENT(Role.REVIEWER),
    EDIT(Role.EDITOR),
}

data class ShareLink(
    val id: String,
    val videoId: VideoId,
    val tokenHash: String,
    val scope: ShareScope,
    val createdBy: UserId,
    val createdAtMicros: Long,
    val expiresAtMicros: Long? = null,
    val maxUses: Int? = null,
    val uses: Int = 0,
    val revoked: Boolean = false,
    val label: String = "",
) {
    init {
        require(id.isNotBlank()) { "link id required" }
        require(maxUses == null || maxUses > 0) { "maxUses must be positive" }
        require(uses >= 0) { "uses must not be negative" }
    }

    fun isUsableAt(nowMicros: Long): Boolean =
        !revoked &&
            (expiresAtMicros == null || nowMicros < expiresAtMicros) &&
            (maxUses == null || uses < maxUses)

    fun unusableReason(nowMicros: Long): String? =
        when {
            revoked -> "revoked"
            expiresAtMicros != null && nowMicros >= expiresAtMicros -> "expired"
            maxUses != null && uses >= maxUses -> "use limit reached"
            else -> null
        }
}

data class CreatedShareLink(
    val link: ShareLink,
    val rawToken: String,
)

class ShareLinkStore(
    private val ids: IdGenerator = SequentialIdGenerator(),
) {
    private val links = LinkedHashMap<String, ShareLink>()

    /**
     * Creates a link. Token entropy comes from the caller's seeded RNG in
     * tests, or a CSPRNG adapter in production hosts; the store only ever
     * keeps the hash.
     */
    fun create(
        videoId: VideoId,
        createdBy: UserId,
        scope: ShareScope,
        nowMicros: Long,
        tokenEntropy: String,
        expiresAtMicros: Long? = null,
        maxUses: Int? = null,
        label: String = "",
    ): CreatedShareLink {
        require(tokenEntropy.length >= 16) { "token entropy too short" }
        val id = ids.next("link")
        val rawToken = "$id.${AuditHash.sha256Hex("$tokenEntropy|$id|$nowMicros").take(32)}"
        val link =
            ShareLink(
                id = id,
                videoId = videoId,
                tokenHash = AuditHash.sha256Hex(rawToken),
                scope = scope,
                createdBy = createdBy,
                createdAtMicros = nowMicros,
                expiresAtMicros = expiresAtMicros,
                maxUses = maxUses,
                label = label,
            )
        links[id] = link
        return CreatedShareLink(link, rawToken)
    }

    /** Validates a presented token and consumes one use. */
    fun redeem(
        rawToken: String,
        nowMicros: Long,
    ): Outcome<ShareLink> {
        val id = rawToken.substringBefore('.', "")
        val link = links[id] ?: return err(CollabError.NotFound("share-link", id))
        if (!constantTimeEquals(link.tokenHash, AuditHash.sha256Hex(rawToken))) {
            return err(CollabError.Validation("token", "invalid token"))
        }
        link.unusableReason(nowMicros)?.let { reason ->
            return err(CollabError.Validation("share-link", reason))
        }
        val used = link.copy(uses = link.uses + 1)
        links[id] = used
        return ok(used)
    }

    fun revoke(id: String): Boolean {
        val link = links[id] ?: return false
        links[id] = link.copy(revoked = true)
        return true
    }

    fun revokeAllForVideo(videoId: VideoId): Int {
        var count = 0
        for ((id, link) in links.entries.toList()) {
            if (link.videoId == videoId && !link.revoked) {
                links[id] = link.copy(revoked = true)
                count++
            }
        }
        return count
    }

    fun linksForVideo(videoId: VideoId): List<ShareLink> = links.values.filter { it.videoId == videoId }.sortedBy { it.createdAtMicros }

    fun activeLinks(
        videoId: VideoId,
        nowMicros: Long,
    ): List<ShareLink> = linksForVideo(videoId).filter { it.isUsableAt(nowMicros) }

    /** Prunes expired/revoked links older than the retention window. */
    fun prune(
        nowMicros: Long,
        retentionMicros: Long,
    ): Int {
        val keys =
            links.values
                .filter { link ->
                    !link.isUsableAt(nowMicros) &&
                        nowMicros - link.createdAtMicros > retentionMicros
                }.map { it.id }
        keys.forEach { links.remove(it) }
        return keys.size
    }

    companion object {
        /** Length-checked XOR comparison; avoids early-exit timing leaks. */
        fun constantTimeEquals(
            a: String,
            b: String,
        ): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
            return diff == 0
        }
    }
}

/** Effective access resolution: participant role vs share-link scope. */
object AccessResolver {
    data class Access(
        val role: Role,
        val via: String,
    ) {
        fun can(capability: Capability): Boolean = RolePermissions.can(role, capability)
    }

    fun resolve(
        participant: Participant?,
        link: ShareLink?,
    ): Access? {
        val candidates = mutableListOf<Access>()
        participant?.let { candidates.add(Access(it.role, "participant")) }
        link?.let { candidates.add(Access(it.scope.role, "share-link:${it.id}")) }
        return candidates.maxByOrNull { it.role.privilege }
    }

    /** A muted participant keeps view access regardless of link scope. */
    fun resolveWithMute(
        participant: Participant?,
        link: ShareLink?,
    ): Access? {
        val access = resolve(participant, link) ?: return null
        if (participant?.muted == true && access.role.privilege > Role.VIEWER.privilege) {
            return Access(Role.VIEWER, "muted")
        }
        return access
    }
}
