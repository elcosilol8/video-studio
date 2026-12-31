package com.rotalex.videostudio.core.engine.web

/** Share links, embeds, feature flags, account settings (#90/#91). */
enum class ShareAccess { VIEW, COMMENT, EDIT }

data class ShareLink(
    val id: String,
    val accountId: String,
    val videoId: String,
    val tokenHash: String,
    val access: ShareAccess,
    val createdBy: String,
    val createdAtMs: Long,
    val expiresAtMs: Long? = null,
    val passwordHash: String? = null,
    var revoked: Boolean = false,
    var viewCount: Long = 0,
    val allowDownload: Boolean = false,
) {
    fun isUsable(nowMs: Long) = !revoked && (expiresAtMs == null || nowMs < expiresAtMs)

    fun toJson() =
        jsonObj {
            "id" to id
            "accountId" to accountId
            "videoId" to videoId
            "access" to access.name.lowercase()
            "createdBy" to createdBy
            "createdAt" to createdAtMs
            putIf("expiresAt", expiresAtMs?.let { JsonNumber.of(it) })
            "hasPassword" to (passwordHash != null)
            "revoked" to revoked
            "viewCount" to viewCount
            "allowDownload" to allowDownload
        }
}

object Sharing {
    fun mint(
        api: FactoryApi,
        accountId: String,
        videoId: String,
        access: ShareAccess,
        createdBy: String,
        nowMs: Long,
        expiresAtMs: Long? = null,
        password: String? = null,
        allowDownload: Boolean = false,
    ): Pair<ShareLink, String> {
        val token = api.rng.token("shr_", 24)
        val link =
            ShareLink(
                api.rng.token("lnk_", 12),
                accountId,
                videoId,
                ETags.sha256Hex(token),
                access,
                createdBy,
                nowMs,
                expiresAtMs,
                password?.let { Passwords.hash(it, api.rng.nextBytes(16), iterations = 50_000) },
                allowDownload = allowDownload,
            )
        api.shareLinks += link
        return link to token
    }

    fun resolve(
        api: FactoryApi,
        token: String,
        nowMs: Long,
        password: String? = null,
    ): ShareLink? {
        val hash = ETags.sha256Hex(token)
        val link =
            api.shareLinks.firstOrNull {
                ETags.constantTimeEquals(it.tokenHash, hash)
            } ?: return null
        if (!link.isUsable(nowMs)) return null
        if (link.passwordHash != null &&
            (password == null || !Passwords.verify(password, link.passwordHash))
        ) {
            return null
        }
        link.viewCount++
        return link
    }

    fun embedHtml(
        publicBaseUrl: String,
        token: String,
        width: Int = 405,
        height: Int = 720,
        autoplay: Boolean = false,
    ): String {
        val src = "$publicBaseUrl/embed/$token" + if (autoplay) "?autoplay=1" else ""
        return """<iframe src="$src" width="$width" height="$height" """ +
            """style="border:0" allow="autoplay; fullscreen" allowfullscreen """ +
            """loading="lazy" title="Video Studio player"></iframe>"""
    }

    fun oEmbed(
        publicBaseUrl: String,
        token: String,
        title: String,
        width: Int,
        height: Int,
        thumbnailUrl: String?,
    ): JsonObject =
        jsonObj {
            "version" to "1.0"
            "type" to "video"
            "provider_name" to "Video Studio"
            "provider_url" to publicBaseUrl
            "title" to title
            "width" to width
            "height" to height
            "html" to embedHtml(publicBaseUrl, token, width, height)
            putIf("thumbnail_url", thumbnailUrl?.let { JsonString(it) })
        }

    fun openGraph(
        title: String,
        description: String,
        url: String,
        imageUrl: String?,
        videoUrl: String?,
    ): Map<String, String> {
        val tags =
            linkedMapOf(
                "og:type" to "video.other",
                "og:title" to title,
                "og:description" to description.take(200),
                "og:url" to url,
                "twitter:card" to "player",
                "twitter:title" to title,
            )
        imageUrl?.let { tags["og:image"] = it }
        videoUrl?.let {
            tags["og:video"] = it
            tags["og:video:type"] = "video/mp4"
        }
        return tags
    }
}

data class FeatureFlag(
    val key: String,
    val enabled: Boolean,
    val rolloutPercent: Int = 100,
    val accountIds: Set<String> = emptySet(),
    val description: String = "",
)

class FeatureFlags(
    flags: List<FeatureFlag>,
) {
    private val byKey = flags.associateBy { it.key }

    fun isEnabled(
        key: String,
        accountId: String,
    ): Boolean {
        val flag = byKey[key] ?: return false
        if (!flag.enabled) return false
        if (flag.accountIds.isNotEmpty()) return accountId in flag.accountIds
        if (flag.rolloutPercent >= 100) return true
        if (flag.rolloutPercent <= 0) return false
        val bucket = (ETags.sha256Hex("$key:$accountId").take(8).toLong(16) % 100).toInt()
        return bucket < flag.rolloutPercent
    }

    fun enabledFor(accountId: String): Set<String> = byKey.keys.filter { isEnabled(it, accountId) }.toSet()

    companion object {
        val DEFAULTS =
            FeatureFlags(
                listOf(
                    FeatureFlag("web-editor-v2", true, description = "New timeline editor"),
                    FeatureFlag("karaoke-captions", true, description = "Word-level captions"),
                    FeatureFlag(
                        "collab-presence",
                        true,
                        rolloutPercent = 50,
                        description = "Live presence cursors",
                    ),
                    FeatureFlag("ai-voice", false, description = "Synthetic voiceover"),
                    FeatureFlag(
                        "batch-render",
                        true,
                        rolloutPercent = 25,
                        description = "Render many videos at once",
                    ),
                    FeatureFlag("public-share-links", true, description = "Share links + embeds"),
                ),
            )
    }
}

data class AccountSettings(
    val defaultPresetId: String = "reels-1080x1920",
    val defaultFps: Int = 30,
    val defaultWidth: Int = 1080,
    val defaultHeight: Int = 1920,
    val autosaveEnabled: Boolean = true,
    val emailOnRenderDone: Boolean = true,
    val emailOnInvite: Boolean = true,
    val weeklyDigest: Boolean = false,
    val brandColors: List<String> = listOf("#0A1128", "#FFC300", "#4CC9F0"),
    val brandFontId: String = "inter",
    val watermarkAssetId: String? = null,
    val requireApprovalBeforePublish: Boolean = false,
) {
    fun validate(): List<String> {
        val issues = mutableListOf<String>()
        if (ExportPresets.byId(defaultPresetId) == null) issues += "unknown default preset"
        if (defaultFps !in setOf(12, 15, 24, 25, 30, 48, 50, 60)) issues += "unsupported fps"
        if (brandColors.any { Rgba.parse(it) == null }) issues += "invalid brand color"
        if (brandColors.size > 12) issues += "at most 12 brand colors"
        if (FontCatalog.font(brandFontId) == null) issues += "unknown brand font"
        return issues
    }

    fun toJson() =
        jsonObj {
            "defaultPresetId" to defaultPresetId
            "defaultFps" to defaultFps
            "defaultWidth" to defaultWidth
            "defaultHeight" to defaultHeight
            "autosaveEnabled" to autosaveEnabled
            "emailOnRenderDone" to emailOnRenderDone
            "emailOnInvite" to emailOnInvite
            "weeklyDigest" to weeklyDigest
            "brandColors" to brandColors.toJsonArray()
            "brandFontId" to brandFontId
            putIf("watermarkAssetId", watermarkAssetId?.let { JsonString(it) })
            "requireApprovalBeforePublish" to requireApprovalBeforePublish
        }

    companion object {
        fun fromJson(
            o: JsonObject,
            base: AccountSettings = AccountSettings(),
        ): AccountSettings =
            base.copy(
                defaultPresetId = o.string("defaultPresetId") ?: base.defaultPresetId,
                defaultFps = o.int("defaultFps") ?: base.defaultFps,
                defaultWidth = o.int("defaultWidth") ?: base.defaultWidth,
                defaultHeight = o.int("defaultHeight") ?: base.defaultHeight,
                autosaveEnabled = o.bool("autosaveEnabled") ?: base.autosaveEnabled,
                emailOnRenderDone = o.bool("emailOnRenderDone") ?: base.emailOnRenderDone,
                emailOnInvite = o.bool("emailOnInvite") ?: base.emailOnInvite,
                weeklyDigest = o.bool("weeklyDigest") ?: base.weeklyDigest,
                brandColors =
                    o.arr("brandColors")?.items?.mapNotNull { it.asString() }
                        ?: base.brandColors,
                brandFontId = o.string("brandFontId") ?: base.brandFontId,
                watermarkAssetId =
                    if (o.fields.containsKey("watermarkAssetId")) {
                        o.string("watermarkAssetId")
                    } else {
                        base.watermarkAssetId
                    },
                requireApprovalBeforePublish =
                    o.bool("requireApprovalBeforePublish")
                        ?: base.requireApprovalBeforePublish,
            )
    }
}
