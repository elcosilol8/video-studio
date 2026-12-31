package com.rotalex.videostudio.core.engine.factory

enum class VideoStatus {
    DRAFT,
    RENDERING,
    READY,
    IN_REVIEW,
    APPROVED,
    SCHEDULED,
    PUBLISHED,
    FAILED,
    ARCHIVED,
    TRASHED,
    ;

    fun isPublishable(): Boolean = this == APPROVED || this == READY

    fun isTerminal(): Boolean = this == TRASHED

    companion object {
        private val transitions: Map<VideoStatus, Set<VideoStatus>> =
            mapOf(
                DRAFT to setOf(RENDERING, ARCHIVED, TRASHED),
                RENDERING to setOf(READY, FAILED, DRAFT),
                READY to setOf(IN_REVIEW, APPROVED, SCHEDULED, RENDERING, ARCHIVED, TRASHED),
                IN_REVIEW to setOf(APPROVED, DRAFT, READY),
                APPROVED to setOf(SCHEDULED, PUBLISHED, READY, ARCHIVED),
                SCHEDULED to setOf(PUBLISHED, APPROVED, ARCHIVED),
                PUBLISHED to setOf(ARCHIVED, READY),
                FAILED to setOf(DRAFT, RENDERING, TRASHED),
                ARCHIVED to setOf(DRAFT, READY, TRASHED),
                TRASHED to setOf(DRAFT, ARCHIVED),
            )

        fun canTransition(
            from: VideoStatus,
            to: VideoStatus,
        ): Boolean = from == to || transitions[from]?.contains(to) == true
    }
}

enum class VideoKind {
    REEL,
    SHORT,
    STORY,
    LONG_FORM,
    AD,
    TUTORIAL,
    EXPLAINER,
    MEME,
    PODCAST_CLIP,
    PRODUCT,
    TESTIMONIAL,
    ANNOUNCEMENT,
    OTHER,
}

data class VideoSpec(
    val aspectRatio: AspectRatio = AspectRatio.VERTICAL_9_16,
    val widthPx: Int = 1080,
    val heightPx: Int = 1920,
    val fps: Int = 30,
    val durationMs: Long = 45_000,
    val hasAudio: Boolean = true,
    val language: String = "es",
    val captionsBurnedIn: Boolean = true,
) {
    init {
        require(widthPx in 144..7680 && heightPx in 144..7680) { "dimensions out of range" }
        require(widthPx % 2 == 0 && heightPx % 2 == 0) { "dimensions must be even for codecs" }
        require(fps in listOf(12, 15, 24, 25, 30, 50, 60)) { "unsupported fps" }
        require(durationMs in 500..3_600_000) { "duration out of range" }
        require(language.matches(Regex("^[a-z]{2}(-[A-Z]{2})?$"))) { "invalid language" }
    }

    fun frameCount(): Long = durationMs * fps / 1000

    fun durationSec(): Double = durationMs / 1000.0

    fun megapixels(): Double = widthPx.toDouble() * heightPx / 1_000_000.0

    /** Rough uncompressed frame size, for render memory budgeting. */
    fun rawFrameBytes(): Long = widthPx.toLong() * heightPx * 4

    fun describe(): String = "${widthPx}x$heightPx @${fps}fps · ${TextRules.humanDuration(durationMs / 1000)} · ${aspectRatio.label}"
}

data class CatalogVideo(
    val id: String,
    val accountId: String,
    val projectId: String,
    val title: String,
    val slug: String,
    val description: String = "",
    val kind: VideoKind = VideoKind.REEL,
    val status: VideoStatus = VideoStatus.DRAFT,
    val spec: VideoSpec = VideoSpec(),
    val tags: Set<String> = emptySet(),
    val folderId: String? = null,
    val templateId: String? = null,
    val templateVersionId: String? = null,
    val currentVersionId: String? = null,
    val versionCount: Int = 0,
    val thumbnailAssetId: String? = null,
    val caption: String = "",
    val hashtags: List<String> = emptyList(),
    val ownerUserId: String,
    val createdAtEpochSec: Long,
    val updatedAtEpochSec: Long,
    val publishedAtEpochSec: Long? = null,
    val scheduledAtEpochSec: Long? = null,
    val trashedAtEpochSec: Long? = null,
    val storageBytes: Long = 0,
    val viewCount: Long = 0,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.VIDEO)) { "malformed video id" }
        require(title.isNotBlank() && title.length <= 200) { "invalid title" }
        require(TextRules.isSlug(slug)) { "invalid video slug" }
        require(caption.length <= 2200) { "caption exceeds platform limit" }
        require(hashtags.size <= 30) { "too many hashtags" }
        require(hashtags.all { it.startsWith("#") && it.length in 2..64 }) {
            "hashtags must start with #"
        }
        require(versionCount >= 0 && storageBytes >= 0 && viewCount >= 0) {
            "counts must not be negative"
        }
    }

    fun transitionTo(
        target: VideoStatus,
        nowEpochSec: Long,
    ): CatalogVideo {
        if (!VideoStatus.canTransition(status, target)) {
            throw FactoryException(
                FactoryErrorCode.STATE_TRANSITION,
                "video cannot move from $status to $target",
            )
        }
        return copy(
            status = target,
            updatedAtEpochSec = nowEpochSec,
            publishedAtEpochSec =
                if (target == VideoStatus.PUBLISHED) nowEpochSec else publishedAtEpochSec,
            trashedAtEpochSec = if (target == VideoStatus.TRASHED) nowEpochSec else null,
            scheduledAtEpochSec =
                if (target == VideoStatus.PUBLISHED) null else scheduledAtEpochSec,
            revision = revision.next(),
        )
    }

    fun schedule(
        atEpochSec: Long,
        nowEpochSec: Long,
    ): CatalogVideo {
        require(atEpochSec > nowEpochSec) { "schedule time must be in the future" }
        return transitionTo(VideoStatus.SCHEDULED, nowEpochSec)
            .copy(scheduledAtEpochSec = atEpochSec)
    }

    fun retitle(
        newTitle: String,
        nowEpochSec: Long,
    ): CatalogVideo {
        require(newTitle.isNotBlank() && newTitle.length <= 200) { "invalid title" }
        return copy(
            title = newTitle.trim(),
            slug = TextRules.slugify(newTitle),
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )
    }

    fun withCaption(
        caption: String,
        hashtags: List<String>,
        nowEpochSec: Long,
    ): CatalogVideo =
        copy(
            caption = caption,
            hashtags = hashtags,
            updatedAtEpochSec = nowEpochSec,
            revision = revision.next(),
        )

    fun fullCaption(): String =
        (caption.trim() + if (hashtags.isEmpty()) "" else "\n" + hashtags.joinToString(" "))
            .trim()

    fun captionProblems(): List<String> {
        val problems = mutableListOf<String>()
        if (caption.isBlank()) problems += "caption is empty"
        if (fullCaption().length > 2200) problems += "caption + hashtags exceeds 2200 chars"
        if (hashtags.size > 30) problems += "more than 30 hashtags"
        if (hashtags.distinct().size != hashtags.size) problems += "duplicate hashtags"
        return problems
    }

    fun isStaleDraft(
        nowEpochSec: Long,
        thresholdDays: Long = 30,
    ): Boolean =
        status == VideoStatus.DRAFT &&
            nowEpochSec - updatedAtEpochSec > thresholdDays * 86_400L

    fun summaryLine(): String = "$title · $status · ${spec.describe()} · v$versionCount"
}

/** Rendition presets for target platforms; data, not code paths. */
data class RenditionPreset(
    val name: String,
    val aspectRatio: AspectRatio,
    val widthPx: Int,
    val heightPx: Int,
    val fps: Int,
    val videoBitrateKbps: Int,
    val audioBitrateKbps: Int,
    val container: String,
    val maxDurationSec: Int,
    val safeZoneTopPercent: Int,
    val safeZoneBottomPercent: Int,
) {
    fun estimatedBytes(durationSec: Double): Long = ((videoBitrateKbps + audioBitrateKbps) * 1000.0 / 8 * durationSec).toLong()

    fun spec(durationMs: Long): VideoSpec =
        VideoSpec(
            aspectRatio = aspectRatio,
            widthPx = widthPx,
            heightPx = heightPx,
            fps = fps,
            durationMs = durationMs,
        )
}
