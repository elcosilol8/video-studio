package com.rotalex.videostudio.core.engine.publish.platforms

import com.rotalex.videostudio.core.engine.publish.core.graphemeCount

/**
 * Platform capability profiles: the single source of truth every caption,
 * calendar and distribution rule consults. Limits are data, not code, because
 * platforms change them without asking; a profile refresh is a table edit plus
 * a test run, never a logic change scattered across the package.
 *
 * Values reflect the public creator-facing limits known at authoring time and
 * are deliberately conservative where a platform documents a range. They are
 * re-verified against the live platform before a production adapter ships;
 * nothing here claims a live check was performed.
 */

enum class Platform(
    val id: String,
) {
    INSTAGRAM_REELS("instagram_reels"),
    TIKTOK("tiktok"),
    YOUTUBE_SHORTS("youtube_shorts"),
    YOUTUBE_VIDEO("youtube_video"),
    THREADS("threads"),
    X_VIDEO("x_video"),
    FACEBOOK_REELS("facebook_reels"),
    LINKEDIN_VIDEO("linkedin_video"),
    PINTEREST_VIDEO("pinterest_video"),
    WHATSAPP_STATUS("whatsapp_status"),
    ;

    companion object {
        fun fromId(id: String): Platform? = entries.firstOrNull { it.id == id }
    }
}

enum class LinkPolicy {
    /** Links in the caption are clickable. */
    CLICKABLE,

    /** Links are plain text; the bio/profile link is the only exit. */
    BIO_ONLY,

    /** Links render in a description field, not in the short caption. */
    DESCRIPTION,

    /** No link surface at all. */
    NONE,
}

enum class SchedulingSupport {
    /** The platform itself holds the post until the scheduled instant. */
    NATIVE,

    /** The factory must wake up and publish at the instant (no native queue). */
    FACTORY_ONLY,

    /** No scheduling surface; publish-now only. */
    NONE,
}

/** A reduced width:height ratio with tolerance-aware matching. */
data class AspectRatio(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "aspect ratio parts must be positive" }
    }

    val value: Double get() = width.toDouble() / height.toDouble()
    val isVertical: Boolean get() = height > width
    val isSquare: Boolean get() = width == height
    val isHorizontal: Boolean get() = width > height

    /** True when [other] is within [tolerance] relative distance of this ratio. */
    fun matches(
        other: AspectRatio,
        tolerance: Double = 0.02,
    ): Boolean {
        require(tolerance >= 0.0) { "tolerance must not be negative" }
        return kotlin.math.abs(value - other.value) / value <= tolerance
    }

    fun matchesDimensions(
        pixelWidth: Int,
        pixelHeight: Int,
        tolerance: Double = 0.02,
    ): Boolean {
        if (pixelWidth <= 0 || pixelHeight <= 0) return false
        return matches(AspectRatio(pixelWidth, pixelHeight).reduced(), tolerance)
    }

    fun reduced(): AspectRatio {
        val divisor = gcd(width, height)
        return AspectRatio(width / divisor, height / divisor)
    }

    override fun toString(): String = "${reduced().width}:${reduced().height}"

    companion object {
        val VERTICAL_9_16 = AspectRatio(9, 16)
        val PORTRAIT_4_5 = AspectRatio(4, 5)
        val SQUARE_1_1 = AspectRatio(1, 1)
        val HORIZONTAL_16_9 = AspectRatio(16, 9)

        fun parse(text: String): AspectRatio? {
            val parts = text.trim().split(':', '/', 'x')
            if (parts.size != 2) return null
            val w = parts[0].trim().toIntOrNull() ?: return null
            val h = parts[1].trim().toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) return null
            return AspectRatio(w, h).reduced()
        }

        fun ofDimensions(
            pixelWidth: Int,
            pixelHeight: Int,
        ): AspectRatio? = if (pixelWidth > 0 && pixelHeight > 0) AspectRatio(pixelWidth, pixelHeight).reduced() else null

        private fun gcd(
            a: Int,
            b: Int,
        ): Int = if (b == 0) a else gcd(b, a % b)
    }
}

/** Everything the factory needs to know about one distribution surface. */
data class PlatformProfile(
    val platform: Platform,
    val displayName: String,
    val captionLimitGraphemes: Int,
    val titleLimitGraphemes: Int,
    val hashtagLimit: Int,
    val hashtagRecommendedMax: Int,
    val mentionLimit: Int,
    val minDurationSeconds: Int,
    val maxDurationSeconds: Int,
    val acceptedAspectRatios: List<AspectRatio>,
    val maxFileSizeMegabytes: Int,
    val linkPolicy: LinkPolicy,
    val schedulingSupport: SchedulingSupport,
    val schedulingLeadMinutes: Int,
    val schedulingHorizonDays: Int,
    val supportsFirstComment: Boolean,
    val supportsCustomCover: Boolean,
    val supportsAltText: Boolean,
    val supportsAiContentLabel: Boolean,
    val supportsPaidPartnershipLabel: Boolean,
    val supportsCommentsToggle: Boolean,
    val supportsVisibilityChoice: Boolean,
    val supportsPlaylistAssignment: Boolean,
    val supportsLocationTag: Boolean,
    val supportsCollaborators: Boolean,
    val supportsPinnedComment: Boolean,
    val supportsCrosspost: Boolean,
) {
    val hasTitleField: Boolean get() = titleLimitGraphemes > 0
    val acceptsHashtags: Boolean get() = hashtagLimit > 0
    val canScheduleNatively: Boolean get() = schedulingSupport == SchedulingSupport.NATIVE

    fun acceptsAspect(
        ratio: AspectRatio,
        tolerance: Double = 0.02,
    ): Boolean = acceptedAspectRatios.any { it.matches(ratio, tolerance) }

    fun acceptsDuration(durationSeconds: Double): Boolean = durationSeconds >= minDurationSeconds && durationSeconds <= maxDurationSeconds

    /** Earliest instant a native schedule may target, given "now". */
    fun earliestSchedulableEpoch(nowEpochSecond: Long): Long = nowEpochSecond + schedulingLeadMinutes * 60L

    /** Latest instant a native schedule may target; Long.MAX_VALUE when unbounded. */
    fun latestSchedulableEpoch(nowEpochSecond: Long): Long =
        if (schedulingHorizonDays <= 0) {
            Long.MAX_VALUE
        } else {
            nowEpochSecond + schedulingHorizonDays * 86400L
        }

    fun captionFits(caption: String): Boolean = graphemeCount(caption) <= captionLimitGraphemes

    fun captionRemaining(caption: String): Int = captionLimitGraphemes - graphemeCount(caption)
}

object PlatformProfiles {
    val all: List<PlatformProfile> =
        listOf(
            PlatformProfile(
                platform = Platform.INSTAGRAM_REELS,
                displayName = "Instagram Reels",
                captionLimitGraphemes = 2200,
                titleLimitGraphemes = 0,
                hashtagLimit = 30,
                hashtagRecommendedMax = 8,
                mentionLimit = 20,
                minDurationSeconds = 3,
                maxDurationSeconds = 1800,
                acceptedAspectRatios = listOf(AspectRatio.parse("9:16")!!, AspectRatio.parse("4:5")!!, AspectRatio.parse("1:1")!!),
                maxFileSizeMegabytes = 4096,
                linkPolicy = LinkPolicy.BIO_ONLY,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 10,
                schedulingHorizonDays = 75,
                supportsFirstComment = true,
                supportsCustomCover = true,
                supportsAltText = true,
                supportsAiContentLabel = true,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = false,
                supportsLocationTag = true,
                supportsCollaborators = true,
                supportsPinnedComment = true,
                supportsCrosspost = true,
            ),
            PlatformProfile(
                platform = Platform.TIKTOK,
                displayName = "TikTok",
                captionLimitGraphemes = 2200,
                titleLimitGraphemes = 0,
                hashtagLimit = 100,
                hashtagRecommendedMax = 6,
                mentionLimit = 50,
                minDurationSeconds = 3,
                maxDurationSeconds = 3600,
                acceptedAspectRatios = listOf(AspectRatio.parse("9:16")!!, AspectRatio.parse("1:1")!!, AspectRatio.parse("16:9")!!),
                maxFileSizeMegabytes = 4096,
                linkPolicy = LinkPolicy.BIO_ONLY,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 30,
                supportsFirstComment = false,
                supportsCustomCover = true,
                supportsAltText = false,
                supportsAiContentLabel = true,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = true,
                supportsPlaylistAssignment = true,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = true,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.YOUTUBE_SHORTS,
                displayName = "YouTube Shorts",
                captionLimitGraphemes = 5000,
                titleLimitGraphemes = 100,
                hashtagLimit = 60,
                hashtagRecommendedMax = 5,
                mentionLimit = 50,
                minDurationSeconds = 1,
                maxDurationSeconds = 180,
                acceptedAspectRatios = listOf(AspectRatio.parse("9:16")!!, AspectRatio.parse("1:1")!!),
                maxFileSizeMegabytes = 256000,
                linkPolicy = LinkPolicy.DESCRIPTION,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 365,
                supportsFirstComment = false,
                supportsCustomCover = false,
                supportsAltText = false,
                supportsAiContentLabel = true,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = true,
                supportsPlaylistAssignment = true,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = true,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.YOUTUBE_VIDEO,
                displayName = "YouTube",
                captionLimitGraphemes = 5000,
                titleLimitGraphemes = 100,
                hashtagLimit = 60,
                hashtagRecommendedMax = 8,
                mentionLimit = 50,
                minDurationSeconds = 1,
                maxDurationSeconds = 43200,
                acceptedAspectRatios =
                    listOf(
                        AspectRatio.parse("16:9")!!,
                        AspectRatio.parse("9:16")!!,
                        AspectRatio.parse("4:3")!!,
                        AspectRatio.parse("1:1")!!,
                    ),
                maxFileSizeMegabytes = 256000,
                linkPolicy = LinkPolicy.DESCRIPTION,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 365,
                supportsFirstComment = false,
                supportsCustomCover = true,
                supportsAltText = false,
                supportsAiContentLabel = true,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = true,
                supportsPlaylistAssignment = true,
                supportsLocationTag = true,
                supportsCollaborators = true,
                supportsPinnedComment = true,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.THREADS,
                displayName = "Threads",
                captionLimitGraphemes = 500,
                titleLimitGraphemes = 0,
                hashtagLimit = 1,
                hashtagRecommendedMax = 1,
                mentionLimit = 20,
                minDurationSeconds = 1,
                maxDurationSeconds = 300,
                acceptedAspectRatios =
                    listOf(
                        AspectRatio.parse("9:16")!!,
                        AspectRatio.parse("4:5")!!,
                        AspectRatio.parse("1:1")!!,
                        AspectRatio.parse("16:9")!!,
                    ),
                maxFileSizeMegabytes = 1024,
                linkPolicy = LinkPolicy.CLICKABLE,
                schedulingSupport = SchedulingSupport.NONE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 0,
                supportsFirstComment = false,
                supportsCustomCover = false,
                supportsAltText = true,
                supportsAiContentLabel = false,
                supportsPaidPartnershipLabel = false,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = false,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = false,
                supportsCrosspost = true,
            ),
            PlatformProfile(
                platform = Platform.X_VIDEO,
                displayName = "X",
                captionLimitGraphemes = 280,
                titleLimitGraphemes = 0,
                hashtagLimit = 10,
                hashtagRecommendedMax = 2,
                mentionLimit = 20,
                minDurationSeconds = 1,
                maxDurationSeconds = 140,
                acceptedAspectRatios = listOf(AspectRatio.parse("16:9")!!, AspectRatio.parse("1:1")!!, AspectRatio.parse("9:16")!!),
                maxFileSizeMegabytes = 512,
                linkPolicy = LinkPolicy.CLICKABLE,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 365,
                supportsFirstComment = false,
                supportsCustomCover = false,
                supportsAltText = true,
                supportsAiContentLabel = false,
                supportsPaidPartnershipLabel = false,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = false,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = false,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.FACEBOOK_REELS,
                displayName = "Facebook Reels",
                captionLimitGraphemes = 2200,
                titleLimitGraphemes = 0,
                hashtagLimit = 30,
                hashtagRecommendedMax = 6,
                mentionLimit = 20,
                minDurationSeconds = 3,
                maxDurationSeconds = 1800,
                acceptedAspectRatios = listOf(AspectRatio.parse("9:16")!!, AspectRatio.parse("4:5")!!, AspectRatio.parse("1:1")!!),
                maxFileSizeMegabytes = 4096,
                linkPolicy = LinkPolicy.CLICKABLE,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 10,
                schedulingHorizonDays = 75,
                supportsFirstComment = true,
                supportsCustomCover = true,
                supportsAltText = true,
                supportsAiContentLabel = true,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = false,
                supportsLocationTag = true,
                supportsCollaborators = false,
                supportsPinnedComment = true,
                supportsCrosspost = true,
            ),
            PlatformProfile(
                platform = Platform.LINKEDIN_VIDEO,
                displayName = "LinkedIn",
                captionLimitGraphemes = 3000,
                titleLimitGraphemes = 0,
                hashtagLimit = 30,
                hashtagRecommendedMax = 4,
                mentionLimit = 20,
                minDurationSeconds = 3,
                maxDurationSeconds = 900,
                acceptedAspectRatios =
                    listOf(
                        AspectRatio.parse("16:9")!!,
                        AspectRatio.parse("1:1")!!,
                        AspectRatio.parse("9:16")!!,
                        AspectRatio.parse("4:5")!!,
                    ),
                maxFileSizeMegabytes = 5120,
                linkPolicy = LinkPolicy.CLICKABLE,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 90,
                supportsFirstComment = false,
                supportsCustomCover = true,
                supportsAltText = true,
                supportsAiContentLabel = false,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = true,
                supportsPlaylistAssignment = false,
                supportsLocationTag = true,
                supportsCollaborators = false,
                supportsPinnedComment = false,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.PINTEREST_VIDEO,
                displayName = "Pinterest",
                captionLimitGraphemes = 500,
                titleLimitGraphemes = 100,
                hashtagLimit = 20,
                hashtagRecommendedMax = 5,
                mentionLimit = 10,
                minDurationSeconds = 4,
                maxDurationSeconds = 900,
                acceptedAspectRatios =
                    listOf(
                        AspectRatio.parse("9:16")!!,
                        AspectRatio.parse("2:3")!!,
                        AspectRatio.parse("1:1")!!,
                        AspectRatio.parse("16:9")!!,
                    ),
                maxFileSizeMegabytes = 2048,
                linkPolicy = LinkPolicy.CLICKABLE,
                schedulingSupport = SchedulingSupport.NATIVE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 30,
                supportsFirstComment = false,
                supportsCustomCover = true,
                supportsAltText = true,
                supportsAiContentLabel = false,
                supportsPaidPartnershipLabel = true,
                supportsCommentsToggle = true,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = true,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = false,
                supportsCrosspost = false,
            ),
            PlatformProfile(
                platform = Platform.WHATSAPP_STATUS,
                displayName = "WhatsApp Status",
                captionLimitGraphemes = 700,
                titleLimitGraphemes = 0,
                hashtagLimit = 0,
                hashtagRecommendedMax = 0,
                mentionLimit = 0,
                minDurationSeconds = 1,
                maxDurationSeconds = 60,
                acceptedAspectRatios = listOf(AspectRatio.parse("9:16")!!),
                maxFileSizeMegabytes = 16,
                linkPolicy = LinkPolicy.NONE,
                schedulingSupport = SchedulingSupport.NONE,
                schedulingLeadMinutes = 0,
                schedulingHorizonDays = 0,
                supportsFirstComment = false,
                supportsCustomCover = false,
                supportsAltText = false,
                supportsAiContentLabel = false,
                supportsPaidPartnershipLabel = false,
                supportsCommentsToggle = false,
                supportsVisibilityChoice = false,
                supportsPlaylistAssignment = false,
                supportsLocationTag = false,
                supportsCollaborators = false,
                supportsPinnedComment = false,
                supportsCrosspost = false,
            ),
        )

    private val byPlatform: Map<Platform, PlatformProfile> = all.associateBy { it.platform }

    fun of(platform: Platform): PlatformProfile = byPlatform.getValue(platform)

    fun fromId(id: String): PlatformProfile? = Platform.fromId(id)?.let { of(it) }

    /** Vertical-first surfaces: the factory's default distribution set. */
    val verticalFirst: List<PlatformProfile> =
        all.filter { it.acceptedAspectRatios.firstOrNull()?.isVertical == true }

    val nativelySchedulable: List<PlatformProfile> = all.filter { it.canScheduleNatively }

    /** Platforms whose caption can hold [caption] without adaptation. */
    fun fittingCaption(caption: String): List<PlatformProfile> = all.filter { it.captionFits(caption) }

    /** Platforms accepting a video of this shape and length. */
    fun fittingMedia(
        ratio: AspectRatio,
        durationSeconds: Double,
    ): List<PlatformProfile> = all.filter { it.acceptsAspect(ratio) && it.acceptsDuration(durationSeconds) }
}

/** Media facts the publish gate checks before anything is queued. */
data class MediaSpec(
    val pixelWidth: Int,
    val pixelHeight: Int,
    val durationSeconds: Double,
    val fileSizeBytes: Long,
    val videoCodec: String,
    val audioCodec: String?,
    val frameRate: Double,
    val hasAudioTrack: Boolean,
    val loudnessLufs: Double?,
) {
    val aspectRatio: AspectRatio? get() = AspectRatio.ofDimensions(pixelWidth, pixelHeight)
    val fileSizeMegabytes: Double get() = fileSizeBytes / 1_000_000.0
    val isVertical: Boolean get() = pixelHeight > pixelWidth
}

enum class MediaIssueSeverity { BLOCKER, WARNING }

data class MediaIssue(
    val code: String,
    val severity: MediaIssueSeverity,
    val message: String,
)

data class MediaValidation(
    val profile: PlatformProfile,
    val issues: List<MediaIssue>,
) {
    val blockers: List<MediaIssue> get() = issues.filter { it.severity == MediaIssueSeverity.BLOCKER }
    val warnings: List<MediaIssue> get() = issues.filter { it.severity == MediaIssueSeverity.WARNING }
    val isPublishable: Boolean get() = blockers.isEmpty()
}

/**
 * Pre-flight media validation against a platform profile. Loudness is checked
 * against the factory gate (-14 LUFS target, -15.5..-13.5 accepted) because a
 * platform's own normalisation cannot rescue a badly mixed master.
 */
object MediaValidator {
    const val LOUDNESS_TARGET_LUFS: Double = -14.0
    const val LOUDNESS_MIN_LUFS: Double = -15.5
    const val LOUDNESS_MAX_LUFS: Double = -13.5
    const val MIN_SHORT_EDGE_PIXELS: Int = 540
    const val RECOMMENDED_SHORT_EDGE_PIXELS: Int = 1080

    private val acceptedVideoCodecs = setOf("h264", "hevc", "h265", "vp9", "av1", "mpeg4")
    private val acceptedAudioCodecs = setOf("aac", "mp3", "opus", "vorbis")

    fun validate(
        spec: MediaSpec,
        profile: PlatformProfile,
    ): MediaValidation {
        val issues = mutableListOf<MediaIssue>()
        val ratio = spec.aspectRatio
        if (ratio == null) {
            issues += blocker("media.dimensions", "pixel dimensions must be positive")
        } else if (!profile.acceptsAspect(ratio)) {
            issues +=
                blocker(
                    "media.aspect",
                    "${profile.displayName} does not accept $ratio " +
                        "(accepted: ${profile.acceptedAspectRatios.joinToString()})",
                )
        }
        if (spec.durationSeconds < profile.minDurationSeconds) {
            issues +=
                blocker(
                    "media.duration.short",
                    "duration ${spec.durationSeconds}s is below the ${profile.minDurationSeconds}s minimum",
                )
        }
        if (spec.durationSeconds > profile.maxDurationSeconds) {
            issues +=
                blocker(
                    "media.duration.long",
                    "duration ${spec.durationSeconds}s exceeds the ${profile.maxDurationSeconds}s maximum",
                )
        }
        if (spec.fileSizeMegabytes > profile.maxFileSizeMegabytes) {
            issues +=
                blocker(
                    "media.size",
                    "file is ${spec.fileSizeMegabytes} MB, limit is ${profile.maxFileSizeMegabytes} MB",
                )
        }
        if (spec.videoCodec.lowercase() !in acceptedVideoCodecs) {
            issues += blocker("media.codec.video", "unsupported video codec: ${spec.videoCodec}")
        }
        val audioCodec = spec.audioCodec?.lowercase()
        if (spec.hasAudioTrack && audioCodec != null && audioCodec !in acceptedAudioCodecs) {
            issues += warning("media.codec.audio", "audio codec may be transcoded: ${spec.audioCodec}")
        }
        if (!spec.hasAudioTrack) {
            issues += warning("media.audio.missing", "no audio track; silent posts underperform")
        }
        val shortEdge = minOf(spec.pixelWidth, spec.pixelHeight)
        if (shortEdge in 1 until MIN_SHORT_EDGE_PIXELS) {
            issues += blocker("media.resolution", "short edge $shortEdge px is below $MIN_SHORT_EDGE_PIXELS px")
        } else if (shortEdge < RECOMMENDED_SHORT_EDGE_PIXELS) {
            issues +=
                warning(
                    "media.resolution.low",
                    "short edge $shortEdge px is below the recommended $RECOMMENDED_SHORT_EDGE_PIXELS px",
                )
        }
        if (spec.frameRate < 12.0 || spec.frameRate > 120.0) {
            issues += warning("media.fps", "unusual frame rate: ${spec.frameRate}")
        }
        val loudness = spec.loudnessLufs
        if (loudness == null) {
            issues += warning("media.loudness.unknown", "loudness was not measured")
        } else if (loudness < LOUDNESS_MIN_LUFS || loudness > LOUDNESS_MAX_LUFS) {
            issues +=
                blocker(
                    "media.loudness",
                    "loudness $loudness LUFS is outside $LOUDNESS_MIN_LUFS..$LOUDNESS_MAX_LUFS",
                )
        }
        return MediaValidation(profile, issues)
    }

    fun validateAll(
        spec: MediaSpec,
        profiles: List<PlatformProfile>,
    ): List<MediaValidation> = profiles.map { validate(spec, it) }

    private fun blocker(
        code: String,
        message: String,
    ) = MediaIssue(code, MediaIssueSeverity.BLOCKER, message)

    private fun warning(
        code: String,
        message: String,
    ) = MediaIssue(code, MediaIssueSeverity.WARNING, message)
}
