package com.rotalex.videostudio.core.engine.factory

/** Platform rendition presets shipped with the catalog. */
object RenditionPresets {
    val ALL: List<RenditionPreset> =
        listOf(
            RenditionPreset(
                name = "instagram-reel-1080",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 90,
                safeZoneTopPercent = 14,
                safeZoneBottomPercent = 20,
            ),
            RenditionPreset(
                name = "instagram-reel-720",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 720,
                heightPx = 1280,
                fps = 30,
                videoBitrateKbps = 5000,
                audioBitrateKbps = 128,
                container = "mp4",
                maxDurationSec = 90,
                safeZoneTopPercent = 14,
                safeZoneBottomPercent = 20,
            ),
            RenditionPreset(
                name = "instagram-story",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 60,
                safeZoneTopPercent = 14,
                safeZoneBottomPercent = 18,
            ),
            RenditionPreset(
                name = "instagram-feed-square",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 1080,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 6000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 60,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "instagram-feed-portrait",
                aspectRatio = AspectRatio.PORTRAIT_4_5,
                widthPx = 1080,
                heightPx = 1350,
                fps = 30,
                videoBitrateKbps = 7000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 60,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 8,
            ),
            RenditionPreset(
                name = "tiktok-1080",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 600,
                safeZoneTopPercent = 12,
                safeZoneBottomPercent = 22,
            ),
            RenditionPreset(
                name = "tiktok-720",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 720,
                heightPx = 1280,
                fps = 30,
                videoBitrateKbps = 4500,
                audioBitrateKbps = 128,
                container = "mp4",
                maxDurationSec = 600,
                safeZoneTopPercent = 12,
                safeZoneBottomPercent = 22,
            ),
            RenditionPreset(
                name = "youtube-shorts-1080",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 9000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 180,
                safeZoneTopPercent = 10,
                safeZoneBottomPercent = 18,
            ),
            RenditionPreset(
                name = "youtube-shorts-4k",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 2160,
                heightPx = 3840,
                fps = 30,
                videoBitrateKbps = 35000,
                audioBitrateKbps = 256,
                container = "mp4",
                maxDurationSec = 180,
                safeZoneTopPercent = 10,
                safeZoneBottomPercent = 18,
            ),
            RenditionPreset(
                name = "youtube-1080p",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 1920,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 12000,
                audioBitrateKbps = 256,
                container = "mp4",
                maxDurationSec = 43200,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "youtube-4k",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 3840,
                heightPx = 2160,
                fps = 30,
                videoBitrateKbps = 45000,
                audioBitrateKbps = 320,
                container = "mp4",
                maxDurationSec = 43200,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "youtube-720p",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 1280,
                heightPx = 720,
                fps = 30,
                videoBitrateKbps = 6000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 43200,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "facebook-reel",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 90,
                safeZoneTopPercent = 14,
                safeZoneBottomPercent = 20,
            ),
            RenditionPreset(
                name = "facebook-feed",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 1080,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 6000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 14400,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "x-video-720",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 1280,
                heightPx = 720,
                fps = 30,
                videoBitrateKbps = 6000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 140,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "x-video-vertical",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 720,
                heightPx = 1280,
                fps = 30,
                videoBitrateKbps = 5000,
                audioBitrateKbps = 128,
                container = "mp4",
                maxDurationSec = 140,
                safeZoneTopPercent = 10,
                safeZoneBottomPercent = 15,
            ),
            RenditionPreset(
                name = "linkedin-square",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 1080,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 6000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 600,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "linkedin-landscape",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 1920,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 10000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 600,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "whatsapp-status",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 720,
                heightPx = 1280,
                fps = 30,
                videoBitrateKbps = 3500,
                audioBitrateKbps = 96,
                container = "mp4",
                maxDurationSec = 30,
                safeZoneTopPercent = 10,
                safeZoneBottomPercent = 15,
            ),
            RenditionPreset(
                name = "telegram-video",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 720,
                heightPx = 1280,
                fps = 30,
                videoBitrateKbps = 4000,
                audioBitrateKbps = 128,
                container = "mp4",
                maxDurationSec = 3600,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "web-hero-1080",
                aspectRatio = AspectRatio.LANDSCAPE_16_9,
                widthPx = 1920,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 128,
                container = "webm",
                maxDurationSec = 120,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "web-square-thumb",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 540,
                heightPx = 540,
                fps = 24,
                videoBitrateKbps = 2000,
                audioBitrateKbps = 96,
                container = "webm",
                maxDurationSec = 60,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "archive-master",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 1080,
                heightPx = 1920,
                fps = 30,
                videoBitrateKbps = 25000,
                audioBitrateKbps = 320,
                container = "mov",
                maxDurationSec = 3600,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "archive-master-4k",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 2160,
                heightPx = 3840,
                fps = 30,
                videoBitrateKbps = 80000,
                audioBitrateKbps = 320,
                container = "mov",
                maxDurationSec = 3600,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "preview-low",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 360,
                heightPx = 640,
                fps = 24,
                videoBitrateKbps = 800,
                audioBitrateKbps = 64,
                container = "mp4",
                maxDurationSec = 3600,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "preview-medium",
                aspectRatio = AspectRatio.VERTICAL_9_16,
                widthPx = 540,
                heightPx = 960,
                fps = 30,
                videoBitrateKbps = 1800,
                audioBitrateKbps = 96,
                container = "mp4",
                maxDurationSec = 3600,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "gif-loop",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 480,
                heightPx = 480,
                fps = 15,
                videoBitrateKbps = 1500,
                audioBitrateKbps = 0,
                container = "gif",
                maxDurationSec = 15,
                safeZoneTopPercent = 0,
                safeZoneBottomPercent = 0,
            ),
            RenditionPreset(
                name = "podcast-audiogram",
                aspectRatio = AspectRatio.SQUARE_1_1,
                widthPx = 1080,
                heightPx = 1080,
                fps = 24,
                videoBitrateKbps = 4000,
                audioBitrateKbps = 256,
                container = "mp4",
                maxDurationSec = 3600,
                safeZoneTopPercent = 5,
                safeZoneBottomPercent = 5,
            ),
            RenditionPreset(
                name = "cinema-trailer",
                aspectRatio = AspectRatio.CINEMA_21_9,
                widthPx = 2560,
                heightPx = 1080,
                fps = 24,
                videoBitrateKbps = 20000,
                audioBitrateKbps = 320,
                container = "mp4",
                maxDurationSec = 180,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 3,
            ),
            RenditionPreset(
                name = "slides-4-3",
                aspectRatio = AspectRatio.LANDSCAPE_4_3,
                widthPx = 1440,
                heightPx = 1080,
                fps = 30,
                videoBitrateKbps = 8000,
                audioBitrateKbps = 192,
                container = "mp4",
                maxDurationSec = 3600,
                safeZoneTopPercent = 3,
                safeZoneBottomPercent = 5,
            ),
        )

    fun byName(name: String): RenditionPreset? = ALL.firstOrNull { it.name == name }

    fun forAspect(aspect: AspectRatio): List<RenditionPreset> = ALL.filter { it.aspectRatio == aspect }

    fun names(): List<String> = ALL.map { it.name }

    /** Presets a video of this duration can legally target. */
    fun compatible(
        durationSec: Double,
        aspect: AspectRatio,
    ): List<RenditionPreset> = ALL.filter { it.aspectRatio == aspect && durationSec <= it.maxDurationSec }

    /** Smallest preset that still meets a minimum width, for previews. */
    fun smallestAtLeast(
        aspect: AspectRatio,
        minWidthPx: Int,
    ): RenditionPreset? =
        forAspect(aspect)
            .filter { it.widthPx >= minWidthPx }
            .minByOrNull { it.widthPx * it.heightPx }

    fun validateAgainst(
        preset: RenditionPreset,
        spec: VideoSpec,
    ): List<String> {
        val problems = mutableListOf<String>()
        if (spec.aspectRatio != preset.aspectRatio) {
            problems += "aspect ${spec.aspectRatio.label} != preset ${preset.aspectRatio.label}"
        }
        if (spec.durationSec() > preset.maxDurationSec) {
            problems += "duration ${spec.durationSec()}s exceeds ${preset.maxDurationSec}s"
        }
        if (spec.widthPx < preset.widthPx) {
            problems += "source width ${spec.widthPx} below preset ${preset.widthPx} (upscale)"
        }
        return problems
    }
}

enum class RenditionStatus { QUEUED, RENDERING, READY, FAILED, EXPIRED }

data class Rendition(
    val id: String,
    val accountId: String,
    val videoId: String,
    val versionId: String,
    val presetName: String,
    val status: RenditionStatus = RenditionStatus.QUEUED,
    val assetId: String? = null,
    val sizeBytes: Long = 0,
    val checksum: String? = null,
    val createdAtEpochSec: Long,
    val completedAtEpochSec: Long? = null,
    val expiresAtEpochSec: Long? = null,
    val errorMessage: String? = null,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.RENDITION)) { "malformed rendition id" }
        require(sizeBytes >= 0) { "size must not be negative" }
    }

    fun preset(): RenditionPreset? = RenditionPresets.byName(presetName)

    fun markReady(
        assetId: String,
        sizeBytes: Long,
        checksum: String,
        nowEpochSec: Long,
    ): Rendition =
        copy(
            status = RenditionStatus.READY,
            assetId = assetId,
            sizeBytes = sizeBytes,
            checksum = checksum,
            completedAtEpochSec = nowEpochSec,
            errorMessage = null,
        )

    fun markFailed(
        error: String,
        nowEpochSec: Long,
    ): Rendition =
        copy(
            status = RenditionStatus.FAILED,
            errorMessage = error,
            completedAtEpochSec = nowEpochSec,
        )

    fun isExpired(nowEpochSec: Long): Boolean = expiresAtEpochSec != null && nowEpochSec >= expiresAtEpochSec

    fun effectiveStatus(nowEpochSec: Long): RenditionStatus =
        if (status == RenditionStatus.READY && isExpired(nowEpochSec)) {
            RenditionStatus.EXPIRED
        } else {
            status
        }
}

enum class AssetKind {
    IMAGE,
    VIDEO_CLIP,
    AUDIO,
    MUSIC,
    VOICE,
    FONT,
    LOGO,
    THUMBNAIL,
    SUBTITLE,
    DOCUMENT,
    DATA,
    OTHER,
}

data class CatalogAsset(
    val id: String,
    val accountId: String,
    val projectId: String? = null,
    val name: String,
    val kind: AssetKind,
    val mimeType: String,
    val sizeBytes: Long,
    val checksum: String,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val durationMs: Long? = null,
    val tags: Set<String> = emptySet(),
    val license: String = "owned",
    val attribution: String? = null,
    val createdAtEpochSec: Long,
    val lastUsedAtEpochSec: Long? = null,
    val useCount: Int = 0,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.ASSET)) { "malformed asset id" }
        require(name.isNotBlank()) { "asset name required" }
        require(mimeType.contains('/')) { "invalid mime type" }
        require(sizeBytes >= 0) { "size must not be negative" }
        require(checksum.isNotBlank()) { "checksum required for dedup" }
    }

    fun recordUse(nowEpochSec: Long): CatalogAsset = copy(lastUsedAtEpochSec = nowEpochSec, useCount = useCount + 1)

    fun isUnused(
        nowEpochSec: Long,
        thresholdDays: Long = 180,
    ): Boolean {
        val last = lastUsedAtEpochSec ?: createdAtEpochSec
        return useCount == 0 && nowEpochSec - last > thresholdDays * 86_400L
    }

    fun needsAttribution(): Boolean = license.contains("CC BY", ignoreCase = true) && attribution.isNullOrBlank()

    fun extension(): String = name.substringAfterLast('.', "").lowercase()
}

object AssetRules {
    val MIME_BY_EXTENSION: Map<String, String> =
        mapOf(
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "webp" to "image/webp",
            "gif" to "image/gif",
            "svg" to "image/svg+xml",
            "mp4" to "video/mp4",
            "mov" to "video/quicktime",
            "webm" to "video/webm",
            "mp3" to "audio/mpeg",
            "wav" to "audio/wav",
            "ogg" to "audio/ogg",
            "m4a" to "audio/mp4",
            "flac" to "audio/flac",
            "ttf" to "font/ttf",
            "otf" to "font/otf",
            "woff2" to "font/woff2",
            "srt" to "application/x-subrip",
            "vtt" to "text/vtt",
            "json" to "application/json",
            "csv" to "text/csv",
            "md" to "text/markdown",
            "pdf" to "application/pdf",
            "zip" to "application/zip",
        )

    fun mimeForFileName(fileName: String): String =
        MIME_BY_EXTENSION[fileName.substringAfterLast('.', "").lowercase()]
            ?: "application/octet-stream"

    fun kindForMime(mimeType: String): AssetKind =
        when {
            mimeType.startsWith("image/") -> AssetKind.IMAGE
            mimeType.startsWith("video/") -> AssetKind.VIDEO_CLIP
            mimeType.startsWith("audio/") -> AssetKind.AUDIO
            mimeType.startsWith("font/") -> AssetKind.FONT
            mimeType.contains("subrip") || mimeType == "text/vtt" -> AssetKind.SUBTITLE
            else -> AssetKind.OTHER
        }

    /** Duplicate groups by checksum within an account. */
    fun duplicates(assets: List<CatalogAsset>): Map<String, List<CatalogAsset>> =
        assets.groupBy { it.checksum }.filterValues { it.size > 1 }

    fun reclaimableBytes(assets: List<CatalogAsset>): Long =
        duplicates(assets).values.sumOf { group ->
            group.drop(1).sumOf { it.sizeBytes }
        }

    fun storageByKind(assets: List<CatalogAsset>): Map<AssetKind, Long> =
        assets
            .groupBy { it.kind }
            .mapValues { (_, group) -> group.sumOf { it.sizeBytes } }

    fun largest(
        assets: List<CatalogAsset>,
        limit: Int = 10,
    ): List<CatalogAsset> = assets.sortedByDescending { it.sizeBytes }.take(limit)
}
