package com.rotalex.videostudio.core.engine.encode

/**
 * Delivery platform presets (idea 72): canvas, duration and bitrate
 * ceilings per destination, as data. A ladder rung is checked against a
 * preset before export so an oversized file is caught in planning, not
 * after upload. Values are conservative delivery targets, not guarantees
 * about any platform's current ingest limits.
 */

/** One delivery destination. Zero max means no known limit modeled. */
public data class PlatformPreset(
    public val label: String,
    public val width: Int,
    public val height: Int,
    public val maxFrameRate: Int,
    public val maxDurationSeconds: Int,
    public val maxFileBytes: Long,
    public val maxVideoBitsPerSecond: Long,
    public val audioBitsPerSecond: Long,
) {
    init {
        require(label.isNotBlank()) { "label required" }
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(maxFrameRate > 0) { "maxFrameRate must be positive" }
        require(maxDurationSeconds >= 0 && maxFileBytes >= 0L) { "limits must not be negative" }
        require(maxVideoBitsPerSecond > 0L && audioBitsPerSecond >= 0L) { "bitrates must be positive" }
    }

    /** Aspect ratio width/height. */
    public val aspectRatio: Double get() = width.toDouble() / height.toDouble()

    /** True for portrait destinations. */
    public val isPortrait: Boolean get() = height > width

    /** Largest file the bitrate ceiling produces for [durationSeconds]. */
    public fun bytesAtCeiling(durationSeconds: Double): Long {
        require(durationSeconds >= 0.0) { "durationSeconds must not be negative" }
        return ((maxVideoBitsPerSecond + audioBitsPerSecond) * durationSeconds / 8.0).toLong()
    }
}

/** Platform catalog. */
public object PlatformPresets {
    public val INSTAGRAM_REEL: PlatformPreset = PlatformPreset("Instagram Reel", 1080, 1920, 30, 180, 0L, 25000000L, 160000L)
    public val INSTAGRAM_FEED_4_5: PlatformPreset = PlatformPreset("Instagram Feed 4:5", 1080, 1350, 30, 180, 0L, 25000000L, 160000L)
    public val INSTAGRAM_SQUARE: PlatformPreset = PlatformPreset("Instagram Square", 1080, 1080, 30, 180, 0L, 25000000L, 160000L)
    public val TIKTOK: PlatformPreset = PlatformPreset("TikTok", 1080, 1920, 30, 600, 0L, 20000000L, 128000L)
    public val YOUTUBE_SHORTS: PlatformPreset = PlatformPreset("YouTube Shorts", 1080, 1920, 30, 180, 0L, 25000000L, 160000L)
    public val YOUTUBE_1080P: PlatformPreset = PlatformPreset("YouTube 1080p", 1920, 1080, 60, 0, 0L, 16000000L, 192000L)
    public val YOUTUBE_4K: PlatformPreset = PlatformPreset("YouTube 4K", 3840, 2160, 60, 0, 0L, 45000000L, 192000L)
    public val X_VIDEO: PlatformPreset = PlatformPreset("X Video", 1280, 720, 30, 140, 0L, 25000000L, 128000L)
    public val THREADS: PlatformPreset = PlatformPreset("Threads", 1080, 1920, 30, 300, 0L, 20000000L, 128000L)
    public val WHATSAPP_STATUS: PlatformPreset = PlatformPreset("WhatsApp Status", 720, 1280, 30, 60, 16000000L, 8000000L, 96000L)

    /** All presets. */
    public val ALL: List<PlatformPreset> =
        listOf(
            INSTAGRAM_REEL,
            INSTAGRAM_FEED_4_5,
            INSTAGRAM_SQUARE,
            TIKTOK,
            YOUTUBE_SHORTS,
            YOUTUBE_1080P,
            YOUTUBE_4K,
            X_VIDEO,
            THREADS,
            WHATSAPP_STATUS,
        )

    /** Lookup by label, case-insensitive. */
    public fun byLabel(label: String): PlatformPreset? = ALL.firstOrNull { it.label.equals(label, ignoreCase = true) }

    /** Portrait destinations only. */
    public fun portrait(): List<PlatformPreset> = ALL.filter { it.isPortrait }
}

/** One preset violation found in planning. */
public sealed interface PresetProblem {
    /** Duration exceeds the destination limit. */
    public data class DurationTooLong(
        public val seconds: Double,
        public val maxSeconds: Int,
    ) : PresetProblem

    /** Estimated file exceeds the destination size limit. */
    public data class FileTooLarge(
        public val estimatedBytes: Long,
        public val maxBytes: Long,
    ) : PresetProblem

    /** Canvas does not match the destination canvas. */
    public data class CanvasMismatch(
        public val expectedWidth: Int,
        public val expectedHeight: Int,
        public val actualWidth: Int,
        public val actualHeight: Int,
    ) : PresetProblem

    /** Frame rate exceeds the destination limit. */
    public data class FrameRateTooHigh(
        public val fps: Double,
        public val maxFps: Int,
    ) : PresetProblem
}

/** Preset compliance checks. */
public object PresetCompliance {
    /** Checks a planned export against [preset]; empty means compliant. */
    public fun check(
        preset: PlatformPreset,
        width: Int,
        height: Int,
        fps: Double,
        durationSeconds: Double,
        estimatedBytes: Long,
    ): List<PresetProblem> {
        val problems = mutableListOf<PresetProblem>()
        if (width != preset.width || height != preset.height) {
            problems.add(PresetProblem.CanvasMismatch(preset.width, preset.height, width, height))
        }
        if (fps > preset.maxFrameRate) problems.add(PresetProblem.FrameRateTooHigh(fps, preset.maxFrameRate))
        if (preset.maxDurationSeconds > 0 && durationSeconds > preset.maxDurationSeconds) {
            problems.add(PresetProblem.DurationTooLong(durationSeconds, preset.maxDurationSeconds))
        }
        if (preset.maxFileBytes > 0L && estimatedBytes > preset.maxFileBytes) {
            problems.add(PresetProblem.FileTooLarge(estimatedBytes, preset.maxFileBytes))
        }
        return problems
    }

    /**
     * Video bitrate that fits [preset] size limit for [durationSeconds],
     * capped by the preset ceiling. Null when no size limit is modeled.
     */
    public fun bitrateFittingSizeLimit(
        preset: PlatformPreset,
        durationSeconds: Double,
    ): Long? {
        require(durationSeconds > 0.0) { "durationSeconds must be positive" }
        if (preset.maxFileBytes == 0L) return null
        val totalBits = preset.maxFileBytes * 8L
        val audioBits = (preset.audioBitsPerSecond * durationSeconds).toLong()
        val videoBitsPerSecond = ((totalBits - audioBits) / durationSeconds).toLong()
        return minOf(videoBitsPerSecond, preset.maxVideoBitsPerSecond).coerceAtLeast(0L)
    }
}
