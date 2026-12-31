package com.rotalex.videostudio.core.engine.assets2

import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Variant / transcode planning: given a probed source and delivery targets,
 * produce a deterministic plan (ladder rungs, thumbnails, proxies, audio
 * renditions) with size and cost estimates. Execution is an adapter concern;
 * this file only decides *what* to render and in which order.
 */

enum class VideoCodec(
    val id: String,
    /** Relative bitrate needed for equal quality; H.264 = 1.0. */
    val efficiency: Double,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Double,
    val supportsAlpha: Boolean,
    val supportsHdr: Boolean,
) {
    H264("h264", 1.0, 4096, 2160, 60.0, false, false),
    HEVC("hevc", 0.62, 8192, 4320, 120.0, false, true),
    VP9("vp9", 0.58, 8192, 4320, 120.0, true, true),
    AV1("av1", 0.45, 8192, 4320, 120.0, true, true),
    PRORES("prores", 6.5, 8192, 4320, 120.0, true, true),
    DNXHR("dnxhr", 6.0, 4096, 2160, 60.0, false, false),
    VP8("vp8", 0.85, 4096, 2160, 60.0, true, false),
    MPEG4("mpeg4", 1.6, 1920, 1080, 30.0, false, false),
    ;

    companion object {
        fun fromId(id: String): VideoCodec? =
            when (id.lowercase()) {
                "h264", "avc", "libx264" -> H264
                "hevc", "h265", "libx265" -> HEVC
                "vp9", "libvpx-vp9" -> VP9
                "av1", "libaom-av1", "libsvtav1" -> AV1
                "prores", "prores_ks" -> PRORES
                "dnxhd", "dnxhr" -> DNXHR
                "vp8", "libvpx" -> VP8
                "mpeg4" -> MPEG4
                else -> null
            }
    }
}

enum class AudioCodec(
    val id: String,
    val lossless: Boolean,
    val maxChannels: Int,
) {
    AAC("aac", false, 8),
    MP3("mp3", false, 2),
    OPUS("opus", false, 8),
    VORBIS("vorbis", false, 8),
    FLAC("flac", true, 8),
    ALAC("alac", true, 8),
    PCM("pcm_s16le", true, 8),
    ;

    companion object {
        fun fromId(id: String): AudioCodec? =
            when (id.lowercase()) {
                "aac" -> AAC
                "mp3", "libmp3lame" -> MP3
                "opus", "libopus" -> OPUS
                "vorbis", "libvorbis" -> VORBIS
                "flac" -> FLAC
                "alac" -> ALAC
                "pcm_s16le", "pcm_s24le", "pcm" -> PCM
                else -> null
            }
    }
}

enum class ImageFormat(
    val id: String,
    val supportsAlpha: Boolean,
    val lossy: Boolean,
) {
    JPEG("jpeg", false, true),
    PNG("png", true, false),
    WEBP("webp", true, true),
    AVIF("avif", true, true),
    GIF("gif", true, true),
}

/** Container formats and the codecs they can legally carry. */
enum class ContainerFormat(
    val id: String,
    val extension: String,
) {
    MP4("mp4", "mp4"),
    MOV("mov", "mov"),
    WEBM("webm", "webm"),
    MKV("mkv", "mkv"),
    TS("ts", "ts"),
    M4A("m4a", "m4a"),
    MP3("mp3", "mp3"),
    OGG("ogg", "ogg"),
    FLAC("flac", "flac"),
    WAV("wav", "wav"),
    ;

    fun supportsVideo(codec: VideoCodec): Boolean =
        when (this) {
            MP4, MOV -> codec in setOf(VideoCodec.H264, VideoCodec.HEVC, VideoCodec.AV1, VideoCodec.PRORES)
            WEBM -> codec in setOf(VideoCodec.VP8, VideoCodec.VP9, VideoCodec.AV1)
            MKV -> true
            TS -> codec in setOf(VideoCodec.H264, VideoCodec.HEVC, VideoCodec.MPEG4)
            else -> false
        }

    fun supportsAudio(codec: AudioCodec): Boolean =
        when (this) {
            MP4, MOV, M4A -> codec in setOf(AudioCodec.AAC, AudioCodec.ALAC, AudioCodec.PCM, AudioCodec.MP3)
            WEBM -> codec in setOf(AudioCodec.OPUS, AudioCodec.VORBIS)
            MKV -> true
            TS -> codec in setOf(AudioCodec.AAC, AudioCodec.MP3)
            MP3 -> codec == AudioCodec.MP3
            OGG -> codec in setOf(AudioCodec.OPUS, AudioCodec.VORBIS, AudioCodec.FLAC)
            FLAC -> codec == AudioCodec.FLAC
            WAV -> codec == AudioCodec.PCM
        }

    val isAudioOnly: Boolean get() = this in setOf(M4A, MP3, OGG, FLAC, WAV)

    companion object {
        fun fromId(id: String): ContainerFormat? = entries.firstOrNull { it.id == id.lowercase() }
    }
}

/** A delivery target: where the variant will be played. */
data class DeviceProfile(
    val id: String,
    val name: String,
    val maxDimensions: Dimensions,
    val maxFps: Double,
    val videoCodecs: List<VideoCodec>,
    val audioCodecs: List<AudioCodec>,
    val maxVideoBitrateBps: Long,
    val supportsHdr: Boolean = false,
    val container: ContainerFormat = ContainerFormat.MP4,
) {
    fun accepts(
        codec: VideoCodec,
        dimensions: Dimensions,
        fps: Double,
        bitrateBps: Long,
    ): Boolean =
        codec in videoCodecs &&
            dimensions.width <= maxDimensions.width &&
            dimensions.height <= maxDimensions.height &&
            fps <= maxFps &&
            bitrateBps <= maxVideoBitrateBps
}

object DeviceProfiles {
    val WEB_MODERN =
        DeviceProfile(
            "web-modern",
            "Web (modern browsers)",
            Dimensions(3840, 2160),
            60.0,
            listOf(VideoCodec.AV1, VideoCodec.VP9, VideoCodec.H264),
            listOf(AudioCodec.OPUS, AudioCodec.AAC),
            45_000_000,
            supportsHdr = true,
            container = ContainerFormat.WEBM,
        )
    val WEB_LEGACY =
        DeviceProfile(
            "web-legacy",
            "Web (legacy)",
            Dimensions(1920, 1080),
            30.0,
            listOf(VideoCodec.H264),
            listOf(AudioCodec.AAC, AudioCodec.MP3),
            12_000_000,
        )
    val MOBILE_ANDROID =
        DeviceProfile(
            "mobile-android",
            "Android phones",
            Dimensions(1920, 1080),
            60.0,
            listOf(VideoCodec.H264, VideoCodec.VP9, VideoCodec.AV1),
            listOf(AudioCodec.AAC, AudioCodec.OPUS),
            16_000_000,
        )
    val MOBILE_IOS =
        DeviceProfile(
            "mobile-ios",
            "iPhone / iPad",
            Dimensions(3840, 2160),
            60.0,
            listOf(VideoCodec.HEVC, VideoCodec.H264),
            listOf(AudioCodec.AAC, AudioCodec.ALAC),
            30_000_000,
            supportsHdr = true,
        )
    val VERTICAL_SOCIAL =
        DeviceProfile(
            "vertical-social",
            "Vertical social (9:16)",
            Dimensions(1080, 1920),
            60.0,
            listOf(VideoCodec.H264, VideoCodec.HEVC),
            listOf(AudioCodec.AAC),
            16_000_000,
        )
    val TV_4K =
        DeviceProfile(
            "tv-4k",
            "4K TV",
            Dimensions(3840, 2160),
            60.0,
            listOf(VideoCodec.HEVC, VideoCodec.AV1, VideoCodec.H264),
            listOf(AudioCodec.AAC, AudioCodec.OPUS),
            60_000_000,
            supportsHdr = true,
        )
    val EDIT_PROXY =
        DeviceProfile(
            "edit-proxy",
            "Editing proxy",
            Dimensions(1280, 720),
            60.0,
            listOf(VideoCodec.H264, VideoCodec.PRORES),
            listOf(AudioCodec.PCM, AudioCodec.AAC),
            36_000_000,
            container = ContainerFormat.MOV,
        )

    val all: List<DeviceProfile> =
        listOf(
            WEB_MODERN,
            WEB_LEGACY,
            MOBILE_ANDROID,
            MOBILE_IOS,
            VERTICAL_SOCIAL,
            TV_4K,
            EDIT_PROXY,
        )

    fun byId(id: String): DeviceProfile? = all.firstOrNull { it.id == id }
}

/** One rung of an adaptive bitrate ladder. */
data class LadderRung(
    val dimensions: Dimensions,
    val videoBitrateBps: Long,
    val audioBitrateBps: Long,
    val frameRate: Rational,
) {
    val totalBitrateBps: Long get() = videoBitrateBps + audioBitrateBps

    fun estimatedBytes(durationMs: Long): Long = totalBitrateBps * durationMs / 8000

    fun label(): String = "${dimensions.height}p@${frameRate.fpsLabel()} ${(videoBitrateBps / 1000)}kbps"
}

/** Bitrate model: bits per pixel per frame scaled by codec efficiency. */
object BitrateModel {
    /** Reference quality points (bpp) for H.264 at typical content. */
    const val BPP_LOW: Double = 0.05
    const val BPP_MEDIUM: Double = 0.09
    const val BPP_HIGH: Double = 0.14
    const val BPP_ARCHIVE: Double = 0.22

    fun videoBitrateBps(
        dimensions: Dimensions,
        fps: Double,
        codec: VideoCodec,
        bitsPerPixel: Double = BPP_MEDIUM,
        motionComplexity: Double = 1.0,
    ): Long {
        require(fps > 0) { "fps must be positive" }
        val raw =
            dimensions.pixels * fps * bitsPerPixel *
                codec.efficiency * motionComplexity
        return raw.roundToLong().coerceIn(50_000L, 400_000_000L)
    }

    /** Recommended audio bitrate for a codec/channel/quality combination. */
    fun audioBitrateBps(
        codec: AudioCodec,
        channels: Int,
        highQuality: Boolean = false,
    ): Long {
        if (codec.lossless) {
            // Rough FLAC/ALAC estimate at 48 kHz 16-bit, ~55% of PCM.
            return (48_000L * 16 * channels * 0.55).roundToLong()
        }
        val perChannel =
            when (codec) {
                AudioCodec.OPUS -> if (highQuality) 64_000L else 40_000L
                AudioCodec.AAC -> if (highQuality) 80_000L else 56_000L
                AudioCodec.VORBIS -> if (highQuality) 80_000L else 56_000L
                AudioCodec.MP3 -> if (highQuality) 128_000L else 80_000L
                else -> 64_000L
            }
        val cappedChannels = minOf(channels, codec.maxChannels)
        return perChannel * maxOf(1, cappedChannels)
    }

    /** Estimated still-image size from dimensions, format and quality 0..100. */
    fun imageBytes(
        dimensions: Dimensions,
        format: ImageFormat,
        quality: Int = 82,
    ): Long {
        require(quality in 1..100) { "quality out of range" }
        val qualityFactor = (quality / 82.0).pow(1.6)
        val bytesPerPixel =
            when (format) {
                ImageFormat.JPEG -> 0.28 * qualityFactor
                ImageFormat.WEBP -> 0.19 * qualityFactor
                ImageFormat.AVIF -> 0.12 * qualityFactor
                ImageFormat.PNG -> 1.9
                ImageFormat.GIF -> 0.45
            }
        return maxOf(512L, (dimensions.pixels * bytesPerPixel).roundToLong())
    }
}

/** Standard ladder heights for landscape and vertical content. */
object LadderPlanner {
    val LANDSCAPE_HEIGHTS = listOf(2160, 1440, 1080, 720, 540, 480, 360, 240, 144)
    val VERTICAL_HEIGHTS = listOf(1920, 1600, 1280, 960, 854, 640, 480, 360)
    val SQUARE_HEIGHTS = listOf(1440, 1080, 720, 540, 360)

    /**
     * Builds an adaptive ladder for [source]: never upscales, keeps aspect,
     * even-aligns dimensions, drops rungs above the device cap and ensures
     * strictly decreasing bitrates.
     */
    fun ladder(
        source: Dimensions,
        sourceFps: Rational,
        codec: VideoCodec,
        device: DeviceProfile? = null,
        audioBitrateBps: Long = 128_000,
        bitsPerPixel: Double = BitrateModel.BPP_MEDIUM,
        motionComplexity: Double = 1.0,
        maxRungs: Int = 8,
    ): List<LadderRung> {
        val heights =
            when {
                source.isPortrait -> VERTICAL_HEIGHTS
                source.isSquare -> SQUARE_HEIGHTS
                else -> LANDSCAPE_HEIGHTS
            }
        val fpsCap = device?.maxFps ?: 60.0
        val effectiveFps =
            if (sourceFps.value > fpsCap) {
                // Halve high frame rates for lower rungs instead of odd rates.
                Rational.fromDouble(fpsCap)
            } else {
                sourceFps
            }
        val rungs = ArrayList<LadderRung>()
        for (targetHeight in heights) {
            if (targetHeight > source.height) continue
            if (device != null && targetHeight > device.maxDimensions.height) continue
            val scaledWidth =
                (source.width.toDouble() * targetHeight / source.height)
                    .roundToLong()
                    .toInt()
            val dims = Dimensions(maxOf(2, scaledWidth), targetHeight).evenAligned()
            if (device != null && dims.width > device.maxDimensions.width) continue
            if (dims.width > codec.maxWidth || dims.height > codec.maxHeight) continue
            // Lower rungs halve the frame rate above 30 fps.
            val rungFps =
                if (effectiveFps.value > 30.0 && targetHeight <= 720) {
                    Rational.of(effectiveFps.numerator, effectiveFps.denominator * 2)
                } else {
                    effectiveFps
                }
            var bitrate =
                BitrateModel.videoBitrateBps(
                    dims,
                    rungFps.value,
                    codec,
                    bitsPerPixel,
                    motionComplexity,
                )
            if (device != null) bitrate = minOf(bitrate, device.maxVideoBitrateBps)
            val previous = rungs.lastOrNull()
            if (previous != null && bitrate >= previous.videoBitrateBps) {
                bitrate = (previous.videoBitrateBps * 0.72).roundToLong()
            }
            if (previous != null && dims == previous.dimensions) continue
            rungs.add(LadderRung(dims, bitrate, audioBitrateBps, rungFps))
            if (rungs.size >= maxRungs) break
        }
        if (rungs.isEmpty()) {
            // Source smaller than every standard height: single native rung.
            val dims = source.evenAligned()
            rungs.add(
                LadderRung(
                    dims,
                    BitrateModel.videoBitrateBps(
                        dims,
                        effectiveFps.value,
                        codec,
                        bitsPerPixel,
                        motionComplexity,
                    ),
                    audioBitrateBps,
                    effectiveFps,
                ),
            )
        }
        return rungs
    }

    /** Picks the best rung that fits a bandwidth budget (with headroom). */
    fun rungForBandwidth(
        ladder: List<LadderRung>,
        bandwidthBps: Long,
        headroomRatio: Double = 0.8,
    ): LadderRung? {
        val budget = (bandwidthBps * headroomRatio).roundToLong()
        return ladder
            .filter { it.totalBitrateBps <= budget }
            .maxByOrNull { it.totalBitrateBps }
            ?: ladder.minByOrNull { it.totalBitrateBps }
    }
}

enum class VariantKind {
    TRANSCODE,
    PROXY,
    THUMBNAIL,
    POSTER,
    SPRITE,
    WAVEFORM,
    AUDIO_RENDITION,
    CAPTION_CONVERT,
    IMAGE_RESIZE,
    PREVIEW_GIF,
}

/** One planned output file derived from a source asset. */
data class PlannedVariant(
    val id: String,
    val kind: VariantKind,
    val role: AssetRole,
    val container: ContainerFormat?,
    val videoCodec: VideoCodec?,
    val audioCodec: AudioCodec?,
    val imageFormat: ImageFormat?,
    val dimensions: Dimensions?,
    val frameRate: Rational?,
    val videoBitrateBps: Long?,
    val audioBitrateBps: Long?,
    val estimatedBytes: Long,
    val dependsOn: List<String> = emptyList(),
    val deviceProfileId: String? = null,
    val atMs: Long? = null,
    val notes: String = "",
) {
    /** Deterministic output file name for a source stem. */
    fun fileName(sourceStem: String): String {
        val ext =
            when {
                container != null -> container.extension
                imageFormat != null -> imageFormat.id.replace("jpeg", "jpg")
                kind == VariantKind.WAVEFORM -> "json"
                kind == VariantKind.CAPTION_CONVERT -> "vtt"
                else -> "bin"
            }
        val dimsPart = dimensions?.let { "-${it.width}x${it.height}" } ?: ""
        return "${slugify(sourceStem)}-$id$dimsPart.$ext"
    }
}

/** A complete, ordered transcode plan for one source asset. */
data class TranscodePlan(
    val sourceAssetId: AssetId,
    val variants: List<PlannedVariant>,
    val totalEstimatedBytes: Long,
    val estimatedComputeSeconds: Double,
) {
    /** Variants in dependency order (topological); plan is built ordered. */
    fun executionOrder(): List<PlannedVariant> = variants

    fun validate(): ValidationReport {
        val issues = IssueCollector()
        val ids = variants.map { it.id }
        if (ids.size != ids.toSet().size) {
            issues.error("plan.duplicate-id", "variants", "duplicate variant ids")
        }
        val seen = HashSet<String>()
        for (variant in variants) {
            for (dependency in variant.dependsOn) {
                if (dependency !in seen) {
                    issues.error(
                        "plan.dependency",
                        variant.id,
                        "depends on $dependency which is not planned before it",
                    )
                }
            }
            if (variant.container != null &&
                variant.videoCodec != null &&
                !variant.container.supportsVideo(variant.videoCodec)
            ) {
                issues.error(
                    "plan.container.video",
                    variant.id,
                    "${variant.container} cannot carry ${variant.videoCodec}",
                )
            }
            if (variant.container != null &&
                variant.audioCodec != null &&
                !variant.container.supportsAudio(variant.audioCodec)
            ) {
                issues.error(
                    "plan.container.audio",
                    variant.id,
                    "${variant.container} cannot carry ${variant.audioCodec}",
                )
            }
            if (variant.estimatedBytes <= 0) {
                issues.warning("plan.size", variant.id, "non-positive size estimate")
            }
            seen.add(variant.id)
        }
        return issues.build()
    }
}

/** Options controlling [TranscodePlanner]. */
data class TranscodeOptions(
    val devices: List<DeviceProfile> = listOf(DeviceProfiles.WEB_LEGACY),
    val includeProxy: Boolean = true,
    val includeThumbnails: Boolean = true,
    val thumbnailWidths: List<Int> = listOf(320, 640, 1280),
    val includePoster: Boolean = true,
    val includeSprite: Boolean = false,
    val includeWaveform: Boolean = true,
    val includeAudioRendition: Boolean = false,
    val maxTotalBytes: Long? = null,
    val bitsPerPixel: Double = BitrateModel.BPP_MEDIUM,
    val motionComplexity: Double = 1.0,
    val preferCodecOrder: List<VideoCodec> =
        listOf(
            VideoCodec.AV1,
            VideoCodec.HEVC,
            VideoCodec.VP9,
            VideoCodec.H264,
        ),
)

object TranscodePlanner {
    /**
     * Plans variants for a probed video/audio/image source. The plan is
     * deterministic for identical inputs and respects [TranscodeOptions]
     * byte budget by dropping lowest-priority rungs first.
     */
    fun plan(
        source: AssetRecord,
        probe: MediaProbe,
        options: TranscodeOptions = TranscodeOptions(),
    ): AssetResult<TranscodePlan> {
        val variants = ArrayList<PlannedVariant>()
        val durationMs = probe.durationMs ?: source.durationMs ?: 0L
        when (probe.inferredKind()) {
            MediaKind.VIDEO -> planVideo(source, probe, durationMs, options, variants)
            MediaKind.AUDIO -> planAudio(source, probe, durationMs, options, variants)
            MediaKind.IMAGE, MediaKind.VECTOR -> planImage(source, probe, options, variants)
            else -> return AssetResult.err(
                AssetErrorCode.UNSUPPORTED_FORMAT,
                "cannot plan variants for kind ${probe.inferredKind()}",
            )
        }
        val budgeted = applyBudget(variants, options.maxTotalBytes)
        val totalBytes = budgeted.sumOf { it.estimatedBytes }
        val compute = budgeted.sumOf { estimateComputeSeconds(it, durationMs) }
        val plan = TranscodePlan(source.id, budgeted, totalBytes, compute)
        val report = plan.validate()
        if (report.hasErrors) {
            return AssetResult.err(
                AssetErrorCode.VALIDATION_FAILED,
                "generated plan is invalid",
                report.errors.map { "${it.field}: ${it.message}" },
            )
        }
        return AssetResult.ok(plan)
    }

    private fun planVideo(
        source: AssetRecord,
        probe: MediaProbe,
        durationMs: Long,
        options: TranscodeOptions,
        variants: MutableList<PlannedVariant>,
    ) {
        val video = probe.primaryVideo ?: return
        val sourceDims = video.displayDimensions()
        val audio = probe.primaryAudio
        val audioBitrate =
            if (audio != null) {
                BitrateModel.audioBitrateBps(AudioCodec.AAC, audio.channels)
            } else {
                0L
            }
        for (device in options.devices) {
            val codec =
                options.preferCodecOrder.firstOrNull { it in device.videoCodecs }
                    ?: device.videoCodecs.firstOrNull() ?: continue
            val container = pickContainer(device, codec)
            val audioCodec = pickAudioCodec(container, device)
            val ladder =
                LadderPlanner.ladder(
                    sourceDims,
                    video.frameRate,
                    codec,
                    device,
                    audioBitrateBps =
                        if (audio != null) {
                            BitrateModel.audioBitrateBps(audioCodec, audio.channels)
                        } else {
                            0L
                        },
                    bitsPerPixel = options.bitsPerPixel,
                    motionComplexity = options.motionComplexity,
                )
            for ((index, rung) in ladder.withIndex()) {
                variants.add(
                    PlannedVariant(
                        id = "${device.id}-r$index",
                        kind = VariantKind.TRANSCODE,
                        role = AssetRole.TRANSCODE,
                        container = container,
                        videoCodec = codec,
                        audioCodec = if (audio != null) audioCodec else null,
                        imageFormat = null,
                        dimensions = rung.dimensions,
                        frameRate = rung.frameRate,
                        videoBitrateBps = rung.videoBitrateBps,
                        audioBitrateBps = if (audio != null) rung.audioBitrateBps else null,
                        estimatedBytes = rung.estimatedBytes(durationMs),
                        deviceProfileId = device.id,
                        notes = rung.label(),
                    ),
                )
            }
        }
        if (options.includeProxy && sourceDims.longEdge > 1280) {
            val proxyDims = sourceDims.scaleToLongEdge(1280).evenAligned()
            val bitrate =
                BitrateModel.videoBitrateBps(
                    proxyDims,
                    video.frameRate.value,
                    VideoCodec.H264,
                    BitrateModel.BPP_LOW,
                )
            variants.add(
                PlannedVariant(
                    id = "proxy",
                    kind = VariantKind.PROXY,
                    role = AssetRole.PROXY,
                    container = ContainerFormat.MP4,
                    videoCodec = VideoCodec.H264,
                    audioCodec = if (audio != null) AudioCodec.AAC else null,
                    imageFormat = null,
                    dimensions = proxyDims,
                    frameRate = video.frameRate,
                    videoBitrateBps = bitrate,
                    audioBitrateBps = if (audio != null) audioBitrate else null,
                    estimatedBytes = (bitrate + audioBitrate) * durationMs / 8000,
                ),
            )
        }
        if (options.includePoster) {
            val posterDims = sourceDims.scaleToLongEdge(1280)
            variants.add(
                PlannedVariant(
                    id = "poster",
                    kind = VariantKind.POSTER,
                    role = AssetRole.POSTER,
                    container = null,
                    videoCodec = null,
                    audioCodec = null,
                    imageFormat = ImageFormat.JPEG,
                    dimensions = posterDims,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = null,
                    estimatedBytes = BitrateModel.imageBytes(posterDims, ImageFormat.JPEG),
                    atMs = posterTimestampMs(durationMs),
                ),
            )
        }
        if (options.includeThumbnails) {
            for (width in options.thumbnailWidths) {
                if (width >= sourceDims.width) continue
                val dims =
                    Dimensions(
                        width,
                        maxOf(
                            1,
                            (sourceDims.height.toDouble() * width / sourceDims.width)
                                .roundToLong()
                                .toInt(),
                        ),
                    )
                variants.add(
                    PlannedVariant(
                        id = "thumb-$width",
                        kind = VariantKind.THUMBNAIL,
                        role = AssetRole.THUMBNAIL,
                        container = null,
                        videoCodec = null,
                        audioCodec = null,
                        imageFormat = ImageFormat.WEBP,
                        dimensions = dims,
                        frameRate = null,
                        videoBitrateBps = null,
                        audioBitrateBps = null,
                        estimatedBytes = BitrateModel.imageBytes(dims, ImageFormat.WEBP),
                        atMs = posterTimestampMs(durationMs),
                    ),
                )
            }
        }
        if (options.includeSprite && durationMs > 0) {
            val frameCount = spriteFrameCount(durationMs)
            val tile = Dimensions(160, maxOf(1, 160 * sourceDims.height / sourceDims.width))
            val columns = ceil(kotlin.math.sqrt(frameCount.toDouble())).toInt()
            val rows = (frameCount + columns - 1) / columns
            val spriteDims = Dimensions(tile.width * columns, tile.height * rows)
            variants.add(
                PlannedVariant(
                    id = "sprite",
                    kind = VariantKind.SPRITE,
                    role = AssetRole.SPRITE,
                    container = null,
                    videoCodec = null,
                    audioCodec = null,
                    imageFormat = ImageFormat.JPEG,
                    dimensions = spriteDims,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = null,
                    estimatedBytes = BitrateModel.imageBytes(spriteDims, ImageFormat.JPEG, 70),
                    notes = "$frameCount tiles ${tile.width}x${tile.height}",
                ),
            )
        }
        if (options.includeWaveform && audio != null) {
            variants.add(waveformVariant(durationMs))
        }
        if (options.includeAudioRendition && audio != null) {
            val bitrate = BitrateModel.audioBitrateBps(AudioCodec.AAC, audio.channels, true)
            variants.add(
                PlannedVariant(
                    id = "audio-only",
                    kind = VariantKind.AUDIO_RENDITION,
                    role = AssetRole.AUDIO_STEM,
                    container = ContainerFormat.M4A,
                    videoCodec = null,
                    audioCodec = AudioCodec.AAC,
                    imageFormat = null,
                    dimensions = null,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = bitrate,
                    estimatedBytes = bitrate * durationMs / 8000,
                ),
            )
        }
    }

    private fun planAudio(
        source: AssetRecord,
        probe: MediaProbe,
        durationMs: Long,
        options: TranscodeOptions,
        variants: MutableList<PlannedVariant>,
    ) {
        val audio = probe.primaryAudio ?: return
        val renditions =
            listOf(
                Triple("audio-opus", ContainerFormat.OGG, AudioCodec.OPUS),
                Triple("audio-aac", ContainerFormat.M4A, AudioCodec.AAC),
                Triple("audio-mp3", ContainerFormat.MP3, AudioCodec.MP3),
            )
        for ((id, container, codec) in renditions) {
            val bitrate = BitrateModel.audioBitrateBps(codec, audio.channels, highQuality = true)
            variants.add(
                PlannedVariant(
                    id = id,
                    kind = VariantKind.AUDIO_RENDITION,
                    role = AssetRole.TRANSCODE,
                    container = container,
                    videoCodec = null,
                    audioCodec = codec,
                    imageFormat = null,
                    dimensions = null,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = bitrate,
                    estimatedBytes = bitrate * durationMs / 8000,
                ),
            )
        }
        if (options.includeWaveform) variants.add(waveformVariant(durationMs))
        val probeImage = probe.image
        if (probeImage != null && options.includePoster) {
            val dims = probeImage.dimensions.scaleToLongEdge(800)
            variants.add(
                PlannedVariant(
                    id = "cover",
                    kind = VariantKind.POSTER,
                    role = AssetRole.POSTER,
                    container = null,
                    videoCodec = null,
                    audioCodec = null,
                    imageFormat = ImageFormat.JPEG,
                    dimensions = dims,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = null,
                    estimatedBytes = BitrateModel.imageBytes(dims, ImageFormat.JPEG),
                ),
            )
        }
    }

    private fun planImage(
        source: AssetRecord,
        probe: MediaProbe,
        options: TranscodeOptions,
        variants: MutableList<PlannedVariant>,
    ) {
        val image = probe.image ?: return
        val sourceDims = image.displayDimensions()
        val widths = (options.thumbnailWidths + listOf(1920, 2560)).distinct().sorted()
        for (width in widths) {
            if (width >= sourceDims.width) continue
            val dims =
                Dimensions(
                    width,
                    maxOf(
                        1,
                        (sourceDims.height.toDouble() * width / sourceDims.width)
                            .roundToLong()
                            .toInt(),
                    ),
                )
            val format = if (image.hasAlpha) ImageFormat.WEBP else ImageFormat.JPEG
            variants.add(
                PlannedVariant(
                    id = "resize-$width",
                    kind = VariantKind.IMAGE_RESIZE,
                    role = AssetRole.TRANSCODE,
                    container = null,
                    videoCodec = null,
                    audioCodec = null,
                    imageFormat = format,
                    dimensions = dims,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = null,
                    estimatedBytes = BitrateModel.imageBytes(dims, format),
                ),
            )
        }
        if (!image.hasAlpha) {
            variants.add(
                PlannedVariant(
                    id = "webp-full",
                    kind = VariantKind.IMAGE_RESIZE,
                    role = AssetRole.TRANSCODE,
                    container = null,
                    videoCodec = null,
                    audioCodec = null,
                    imageFormat = ImageFormat.WEBP,
                    dimensions = sourceDims,
                    frameRate = null,
                    videoBitrateBps = null,
                    audioBitrateBps = null,
                    estimatedBytes = BitrateModel.imageBytes(sourceDims, ImageFormat.WEBP),
                ),
            )
        }
    }

    private fun waveformVariant(durationMs: Long): PlannedVariant {
        // 100 peaks per second, 2 bytes per peak in the JSON payload estimate.
        val peaks = maxOf(100L, durationMs / 10)
        return PlannedVariant(
            id = "waveform",
            kind = VariantKind.WAVEFORM,
            role = AssetRole.WAVEFORM,
            container = null,
            videoCodec = null,
            audioCodec = null,
            imageFormat = null,
            dimensions = null,
            frameRate = null,
            videoBitrateBps = null,
            audioBitrateBps = null,
            estimatedBytes = peaks * 6,
            notes = "$peaks peaks",
        )
    }

    /** Poster frame: 10% in, clamped away from black intros/outros. */
    fun posterTimestampMs(durationMs: Long): Long {
        if (durationMs <= 0) return 0
        val tenth = durationMs / 10
        return tenth
            .coerceIn(minOf(500L, durationMs / 2), maxOf(500L, durationMs - 500))
            .coerceAtMost(durationMs)
    }

    /** One sprite tile every 5 seconds, capped at 400 tiles. */
    fun spriteFrameCount(durationMs: Long): Int = (durationMs / 5000).toInt().coerceIn(1, 400)

    private fun pickContainer(
        device: DeviceProfile,
        codec: VideoCodec,
    ): ContainerFormat {
        if (device.container.supportsVideo(codec)) return device.container
        return when (codec) {
            VideoCodec.VP8, VideoCodec.VP9 -> ContainerFormat.WEBM
            VideoCodec.PRORES, VideoCodec.DNXHR -> ContainerFormat.MOV
            else -> ContainerFormat.MP4
        }
    }

    private fun pickAudioCodec(
        container: ContainerFormat,
        device: DeviceProfile,
    ): AudioCodec {
        val preferred = device.audioCodecs.firstOrNull { container.supportsAudio(it) }
        if (preferred != null) return preferred
        return when (container) {
            ContainerFormat.WEBM, ContainerFormat.OGG -> AudioCodec.OPUS
            else -> AudioCodec.AAC
        }
    }

    /**
     * Drops variants until the byte budget fits. Priority: keep poster and
     * the top rung of each device; drop middle rungs, sprites, previews.
     */
    fun applyBudget(
        variants: List<PlannedVariant>,
        maxTotalBytes: Long?,
    ): List<PlannedVariant> {
        if (maxTotalBytes == null) return variants
        var current = variants

        fun total(list: List<PlannedVariant>) = list.sumOf { it.estimatedBytes }
        if (total(current) <= maxTotalBytes) return current
        val dropOrder =
            listOf(
                VariantKind.SPRITE,
                VariantKind.PREVIEW_GIF,
                VariantKind.WAVEFORM,
                VariantKind.THUMBNAIL,
                VariantKind.AUDIO_RENDITION,
                VariantKind.PROXY,
            )
        for (kind in dropOrder) {
            if (total(current) <= maxTotalBytes) break
            current = current.filter { it.kind != kind }
        }
        // Drop transcode rungs from the middle out, keeping first and last.
        while (total(current) > maxTotalBytes) {
            val transcodes = current.filter { it.kind == VariantKind.TRANSCODE }
            if (transcodes.size <= 2) break
            val middle = transcodes[transcodes.size / 2]
            current = current.filter { it.id != middle.id }
        }
        return current
    }

    /** Rough CPU estimate: megapixel-frames scaled by codec cost factor. */
    fun estimateComputeSeconds(
        variant: PlannedVariant,
        durationMs: Long,
    ): Double {
        val dims = variant.dimensions
        val fps = variant.frameRate?.value ?: 0.0
        if (dims == null || fps <= 0.0 || durationMs <= 0) {
            return when (variant.kind) {
                VariantKind.THUMBNAIL, VariantKind.POSTER, VariantKind.IMAGE_RESIZE -> 0.05
                VariantKind.WAVEFORM -> 0.2 + durationMs / 60_000.0
                VariantKind.AUDIO_RENDITION -> 0.1 + durationMs / 120_000.0
                else -> 0.1
            }
        }
        val megapixelFrames = dims.megapixels * fps * (durationMs / 1000.0)
        val codecFactor =
            when (variant.videoCodec) {
                VideoCodec.AV1 -> 0.090
                VideoCodec.VP9 -> 0.045
                VideoCodec.HEVC -> 0.038
                VideoCodec.H264 -> 0.020
                VideoCodec.PRORES, VideoCodec.DNXHR -> 0.008
                else -> 0.025
            }
        return megapixelFrames * codecFactor
    }
}

/** Keyframe / GOP planning helpers for segmented delivery. */
object SegmentPlanner {
    /** Segment count for HLS/DASH style chunking. */
    fun segmentCount(
        durationMs: Long,
        segmentDurationMs: Long = 6000,
    ): Int {
        require(segmentDurationMs > 0) { "segment duration must be positive" }
        if (durationMs <= 0) return 0
        return ceil(durationMs.toDouble() / segmentDurationMs).toInt()
    }

    /** GOP length in frames aligned to segment boundaries. */
    fun gopFrames(
        fps: Rational,
        segmentDurationMs: Long = 6000,
    ): Int {
        val frames = fps.value * segmentDurationMs / 1000.0
        return maxOf(1, frames.roundToLong().toInt())
    }

    /** Estimated segment sizes assuming constant bitrate. */
    fun segmentSizes(
        totalBitrateBps: Long,
        durationMs: Long,
        segmentDurationMs: Long = 6000,
    ): List<Long> {
        val count = segmentCount(durationMs, segmentDurationMs)
        if (count == 0) return emptyList()
        val sizes = ArrayList<Long>(count)
        var remaining = durationMs
        repeat(count) {
            val thisDuration = minOf(segmentDurationMs, remaining)
            sizes.add(totalBitrateBps * thisDuration / 8000)
            remaining -= thisDuration
        }
        return sizes
    }
}
