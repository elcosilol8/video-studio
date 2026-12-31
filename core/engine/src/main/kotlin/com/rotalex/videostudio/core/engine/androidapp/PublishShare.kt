package com.rotalex.videostudio.core.engine.androidapp

/**
 * Publish composer and share-sheet model: per-platform caption limits,
 * hashtag handling, scheduling validation and share targets. Actual
 * posting goes through the platform adapters / Android share intents;
 * validation and copy shaping are pure.
 */
public enum class PublishPlatform(
    public val displayName: String,
    public val captionLimit: Int,
    public val hashtagLimit: Int,
    public val maxDurationMs: Long,
    public val aspectRatios: Set<String>,
) {
    INSTAGRAM_REELS("Instagram Reels", 2_200, 30, 15L * 60 * 1000, setOf("9:16")),
    TIKTOK("TikTok", 2_200, 100, 60L * 60 * 1000, setOf("9:16", "1:1", "16:9")),
    YOUTUBE_SHORTS("YouTube Shorts", 5_000, 15, 3L * 60 * 1000, setOf("9:16")),
    YOUTUBE("YouTube", 5_000, 15, 12L * 3600 * 1000, setOf("16:9")),
    THREADS("Threads", 500, 10, 5L * 60 * 1000, setOf("9:16", "1:1", "16:9")),
    X("X", 280, 10, 140L * 1000, setOf("16:9", "1:1", "9:16")),
}

public data class PublishDraft(
    public val videoId: VideoId,
    public val platform: PublishPlatform,
    public val caption: String = "",
    public val hashtags: List<String> = emptyList(),
    public val scheduledAtMs: EpochMs? = null,
    public val coverFrameMs: Long = 0,
    public val audience: Audience = Audience.PUBLIC,
    public val allowComments: Boolean = true,
) {
    /** Caption plus hashtags, as the platform will receive it. */
    public val fullCaption: String
        get() {
            val tags = hashtags.joinToString(" ") { "#${it.trimStart('#')}" }
            return listOf(caption.trim(), tags)
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
        }

    public val captionRemaining: Int
        get() = platform.captionLimit - fullCaption.length

    public val isScheduled: Boolean get() = scheduledAtMs != null
}

public enum class Audience { PUBLIC, FOLLOWERS, PRIVATE, UNLISTED }

public data class PublishValidation(
    public val errors: List<String>,
    public val warnings: List<String>,
) {
    public val canPublish: Boolean get() = errors.isEmpty()
}

public fun validatePublishDraft(
    draft: PublishDraft,
    video: VideoSummary,
    nowMs: EpochMs,
    role: AccountRole,
): PublishValidation {
    val errors = ArrayList<String>()
    val warnings = ArrayList<String>()
    if (!role.canPublish()) errors += "Your role cannot publish"
    if (draft.fullCaption.length > draft.platform.captionLimit) {
        errors += "Caption is ${draft.fullCaption.length - draft.platform.captionLimit} " +
            "characters over the ${draft.platform.displayName} limit"
    }
    if (draft.hashtags.size > draft.platform.hashtagLimit) {
        errors += "Too many hashtags for ${draft.platform.displayName} " +
            "(max ${draft.platform.hashtagLimit})"
    }
    if (video.durationMs > draft.platform.maxDurationMs) {
        errors += "Video is longer than ${draft.platform.displayName} allows"
    }
    if (video.aspectLabel !in draft.platform.aspectRatios) {
        warnings += "${draft.platform.displayName} prefers " +
            draft.platform.aspectRatios.joinToString(" or ") +
            "; this video is ${video.aspectLabel}"
    }
    val scheduled = draft.scheduledAtMs
    if (scheduled != null) {
        if (scheduled <= nowMs) errors += "Scheduled time is in the past"
        if (scheduled - nowMs > 90L * 24 * 3600 * 1000) {
            errors += "Cannot schedule more than 90 days ahead"
        }
        if (scheduled - nowMs < 5 * 60_000) {
            warnings += "Scheduling less than 5 minutes ahead may publish immediately"
        }
    }
    if (draft.coverFrameMs < 0 || draft.coverFrameMs > video.durationMs) {
        errors += "Cover frame is outside the video"
    }
    if (draft.caption.isBlank() && draft.hashtags.isEmpty()) {
        warnings += "Publishing without a caption"
    }
    val duplicateTags =
        draft.hashtags
            .map { it.trimStart('#').lowercase() }
            .groupBy { it }
            .filterValues { it.size > 1 }
            .keys
    if (duplicateTags.isNotEmpty()) {
        warnings += "Duplicate hashtags: ${duplicateTags.joinToString(", ")}"
    }
    return PublishValidation(errors, warnings)
}

/** Extracts hashtags from caption text (unicode-aware enough for captions). */
public fun extractHashtags(caption: String): List<String> = Regex("#([\\p{L}\\p{N}_]+)").findAll(caption).map { it.groupValues[1] }.toList()

public fun extractMentions(caption: String): List<String> = Regex("@([A-Za-z0-9._]+)").findAll(caption).map { it.groupValues[1] }.toList()

/** Normalises a hashtag: strips #, spaces and punctuation, keeps unicode. */
public fun normaliseHashtag(raw: String): String? {
    val cleaned =
        raw
            .trim()
            .trimStart('#')
            .filter { it.isLetterOrDigit() || it == '_' }
    return cleaned.takeIf { it.isNotEmpty() && it.length <= 100 }
}

/** Truncates a caption to a platform limit without splitting a hashtag. */
public fun truncateCaption(
    caption: String,
    limit: Int,
): String {
    if (caption.length <= limit) return caption
    if (limit <= 1) return caption.take(limit)
    val cut = caption.take(limit - 1)
    val lastSpace = cut.lastIndexOf(' ')
    val base = if (lastSpace > limit / 2) cut.take(lastSpace) else cut
    return base.trimEnd() + "…"
}

/** Share-sheet targets and the intent payload description. */
public enum class ShareTarget {
    SYSTEM_SHARE,
    SAVE_TO_DEVICE,
    COPY_LINK,
    INSTAGRAM,
    TIKTOK,
    WHATSAPP,
    EMAIL,
}

public data class SharePayload(
    public val videoId: VideoId,
    public val title: String,
    public val fileUri: String?,
    public val linkUrl: String?,
    public val mimeType: String = "video/mp4",
) {
    public fun availableTargets(): List<ShareTarget> {
        val targets = ArrayList<ShareTarget>()
        if (fileUri != null) {
            targets += ShareTarget.SYSTEM_SHARE
            targets += ShareTarget.SAVE_TO_DEVICE
            targets += ShareTarget.INSTAGRAM
            targets += ShareTarget.TIKTOK
            targets += ShareTarget.WHATSAPP
        }
        if (linkUrl != null) {
            targets += ShareTarget.COPY_LINK
            targets += ShareTarget.EMAIL
        }
        return targets
    }

    /** Android intent description as data for the shell to build. */
    public fun intentSpec(target: ShareTarget): Map<String, String> =
        when (target) {
            ShareTarget.SYSTEM_SHARE ->
                mapOf(
                    "action" to "android.intent.action.SEND",
                    "type" to mimeType,
                    "extra_stream" to (fileUri ?: ""),
                    "extra_subject" to title,
                )
            ShareTarget.COPY_LINK ->
                mapOf(
                    "action" to "clipboard",
                    "text" to (linkUrl ?: ""),
                )
            ShareTarget.SAVE_TO_DEVICE ->
                mapOf(
                    "action" to "mediastore_insert",
                    "source" to (fileUri ?: ""),
                    "display_name" to sanitiseFileName("$title.mp4"),
                )
            else ->
                mapOf(
                    "action" to "android.intent.action.SEND",
                    "type" to mimeType,
                    "extra_stream" to (fileUri ?: ""),
                    "target" to target.name,
                )
        }
}

/** Scheduled-post queue shown in the publishing tab. */
public data class ScheduledPost(
    public val id: String,
    public val draft: PublishDraft,
    public val state: ScheduledPostState = ScheduledPostState.SCHEDULED,
    public val failureReason: String? = null,
)

public enum class ScheduledPostState { SCHEDULED, PUBLISHING, PUBLISHED, FAILED, CANCELLED }

public fun dueScheduledPosts(
    posts: List<ScheduledPost>,
    nowMs: EpochMs,
): List<ScheduledPost> =
    posts
        .filter { it.state == ScheduledPostState.SCHEDULED }
        .filter { (it.draft.scheduledAtMs ?: Long.MAX_VALUE) <= nowMs }
        .sortedBy { it.draft.scheduledAtMs }

public fun nextScheduledPost(
    posts: List<ScheduledPost>,
    nowMs: EpochMs,
): ScheduledPost? =
    posts
        .filter { it.state == ScheduledPostState.SCHEDULED }
        .filter { (it.draft.scheduledAtMs ?: 0) > nowMs }
        .minByOrNull { it.draft.scheduledAtMs ?: Long.MAX_VALUE }
