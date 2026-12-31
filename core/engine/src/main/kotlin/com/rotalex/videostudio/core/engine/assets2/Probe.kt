package com.rotalex.videostudio.core.engine.assets2

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToLong

/**
 * Media probe metadata model: what a prober (ffprobe, MediaInfo, platform
 * extractor) reports about a file, normalized into typed streams, plus
 * validation and derived metrics. Probing itself is an adapter concern
 * (see Adapters.kt); parsing ffprobe JSON output lives here.
 */

enum class StreamKind { VIDEO, AUDIO, SUBTITLE, DATA, ATTACHMENT }

enum class ColorSpace { BT601, BT709, BT2020, SRGB, DISPLAY_P3, UNKNOWN }

enum class TransferFunction { SDR, PQ, HLG, LINEAR, UNKNOWN }

enum class ScanType { PROGRESSIVE, INTERLACED_TFF, INTERLACED_BFF, UNKNOWN }

enum class AudioChannelLayout(
    val channels: Int,
) {
    MONO(1),
    STEREO(2),
    LAYOUT_2_1(3),
    LAYOUT_5_1(6),
    LAYOUT_7_1(8),
    UNKNOWN(0),
    ;

    companion object {
        fun fromChannels(channels: Int): AudioChannelLayout = entries.firstOrNull { it.channels == channels } ?: UNKNOWN

        fun parse(raw: String): AudioChannelLayout =
            when (raw.trim().lowercase()) {
                "mono" -> MONO
                "stereo" -> STEREO
                "2.1" -> LAYOUT_2_1
                "5.1", "5.1(side)" -> LAYOUT_5_1
                "7.1" -> LAYOUT_7_1
                else -> UNKNOWN
            }
    }
}

sealed interface MediaStream {
    val index: Int
    val codec: String
    val kind: StreamKind
    val language: String?
    val title: String?
    val isDefault: Boolean
    val bitrateBps: Long?
}

data class VideoStream(
    override val index: Int,
    override val codec: String,
    val profile: String? = null,
    val level: String? = null,
    val dimensions: Dimensions,
    val codedDimensions: Dimensions? = null,
    val frameRate: Rational,
    val averageFrameRate: Rational? = null,
    val pixelFormat: String = "",
    val bitDepth: Int = 8,
    val colorSpace: ColorSpace = ColorSpace.UNKNOWN,
    val transfer: TransferFunction = TransferFunction.UNKNOWN,
    val scanType: ScanType = ScanType.PROGRESSIVE,
    val rotationDegrees: Int = 0,
    val sampleAspectRatio: Rational = Rational.of(1, 1),
    override val bitrateBps: Long? = null,
    val frameCount: Long? = null,
    val hasAlpha: Boolean = false,
    override val language: String? = null,
    override val title: String? = null,
    override val isDefault: Boolean = true,
) : MediaStream {
    override val kind: StreamKind = StreamKind.VIDEO

    /** Display dimensions after rotation and sample aspect ratio. */
    fun displayDimensions(): Dimensions {
        val sar = sampleAspectRatio.value
        val stretched =
            if (abs(sar - 1.0) < 0.001) {
                dimensions
            } else {
                Dimensions(
                    maxOf(1, (dimensions.width * sar).roundToLong().toInt()),
                    dimensions.height,
                )
            }
        return stretched.rotated(rotationDegrees)
    }

    val isHdr: Boolean
        get() = transfer == TransferFunction.PQ || transfer == TransferFunction.HLG

    /** Bits per pixel per frame at the stream bitrate; quality indicator. */
    fun bitsPerPixelPerFrame(): Double? {
        val bitrate = bitrateBps ?: return null
        val fps = frameRate.value
        if (fps <= 0) return null
        return bitrate.toDouble() / (dimensions.pixels * fps)
    }

    /** Estimated frame count for a duration when not reported. */
    fun estimatedFrameCount(durationMs: Long): Long = frameCount ?: (durationMs / 1000.0 * frameRate.value).roundToLong()
}

data class AudioStream(
    override val index: Int,
    override val codec: String,
    val sampleRateHz: Int,
    val channels: Int,
    val layout: AudioChannelLayout = AudioChannelLayout.fromChannels(channels),
    val bitDepth: Int? = null,
    override val bitrateBps: Long? = null,
    val integratedLoudnessLufs: Double? = null,
    val truePeakDbtp: Double? = null,
    val loudnessRangeLu: Double? = null,
    override val language: String? = null,
    override val title: String? = null,
    override val isDefault: Boolean = true,
) : MediaStream {
    override val kind: StreamKind = StreamKind.AUDIO

    val isLossless: Boolean
        get() =
            codec.lowercase() in
                setOf(
                    "flac",
                    "alac",
                    "pcm_s16le",
                    "pcm_s24le",
                    "pcm_s32le",
                    "pcm_f32le",
                    "wav",
                    "aiff",
                    "ape",
                    "wavpack",
                )

    /** Uncompressed bitrate implied by rate/channels/depth. */
    fun pcmBitrateBps(): Long? {
        val depth = bitDepth ?: return null
        return sampleRateHz.toLong() * channels * depth
    }

    /** Gain needed to reach a loudness target, clamped to a sane range. */
    fun gainToTargetLufs(targetLufs: Double = -14.0): Double? {
        val loudness = integratedLoudnessLufs ?: return null
        return (targetLufs - loudness).coerceIn(-24.0, 24.0)
    }

    /** True when true peak leaves at least [headroomDb] below full scale. */
    fun peakSafe(headroomDb: Double = 1.0): Boolean? = truePeakDbtp?.let { it <= -headroomDb }
}

data class SubtitleStream(
    override val index: Int,
    override val codec: String,
    override val language: String? = null,
    override val title: String? = null,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    override val isDefault: Boolean = false,
) : MediaStream {
    override val kind: StreamKind = StreamKind.SUBTITLE
    override val bitrateBps: Long? = null

    val isTextBased: Boolean
        get() =
            codec.lowercase() in
                setOf(
                    "subrip",
                    "srt",
                    "webvtt",
                    "vtt",
                    "ass",
                    "ssa",
                    "mov_text",
                    "ttml",
                )
}

data class ImageInfo(
    val dimensions: Dimensions,
    val format: String,
    val bitDepth: Int = 8,
    val colorSpace: ColorSpace = ColorSpace.SRGB,
    val hasAlpha: Boolean = false,
    val isAnimated: Boolean = false,
    val frameCount: Int = 1,
    val dpi: Int? = null,
    val orientationExif: Int = 1,
) {
    /** Dimensions after applying EXIF orientation. */
    fun displayDimensions(): Dimensions =
        if (orientationExif in setOf(5, 6, 7, 8)) {
            Dimensions(dimensions.height, dimensions.width)
        } else {
            dimensions
        }

    /** Print size in inches at the stored (or given) DPI. */
    fun printSizeInches(atDpi: Int = dpi ?: 72): Pair<Double, Double> =
        (dimensions.width.toDouble() / atDpi) to (dimensions.height.toDouble() / atDpi)
}

data class FontInfo(
    val familyName: String,
    val styleName: String = "Regular",
    val weight: Int = 400,
    val isItalic: Boolean = false,
    val isVariable: Boolean = false,
    val glyphCount: Int? = null,
    val unitsPerEm: Int = 1000,
    val supportedScripts: Set<String> = emptySet(),
    val postScriptName: String? = null,
) {
    val isBold: Boolean get() = weight >= 700

    fun weightLabel(): String =
        when {
            weight < 200 -> "Thin"
            weight < 300 -> "ExtraLight"
            weight < 400 -> "Light"
            weight < 500 -> "Regular"
            weight < 600 -> "Medium"
            weight < 700 -> "SemiBold"
            weight < 800 -> "Bold"
            weight < 900 -> "ExtraBold"
            else -> "Black"
        }
}

/** Container-level probe result for one file. */
data class MediaProbe(
    val containerFormat: String,
    val durationMs: Long?,
    val sizeBytes: Long,
    val overallBitrateBps: Long? = null,
    val streams: List<MediaStream> = emptyList(),
    val image: ImageInfo? = null,
    val font: FontInfo? = null,
    val tags: Map<String, String> = emptyMap(),
    val probedWith: String = "unknown",
    val probedAtMs: Long = 0,
) {
    val videoStreams: List<VideoStream> get() = streams.filterIsInstance<VideoStream>()
    val audioStreams: List<AudioStream> get() = streams.filterIsInstance<AudioStream>()
    val subtitleStreams: List<SubtitleStream> get() = streams.filterIsInstance<SubtitleStream>()

    val primaryVideo: VideoStream?
        get() = videoStreams.firstOrNull { it.isDefault } ?: videoStreams.firstOrNull()
    val primaryAudio: AudioStream?
        get() = audioStreams.firstOrNull { it.isDefault } ?: audioStreams.firstOrNull()

    /** Best-known pixel dimensions (video stream or still image). */
    fun dimensions(): Dimensions? = primaryVideo?.displayDimensions() ?: image?.displayDimensions()

    /** Inferred media kind from the probe contents. */
    fun inferredKind(): MediaKind =
        when {
            videoStreams.isNotEmpty() -> MediaKind.VIDEO
            image != null -> if (image.format.lowercase() == "svg") MediaKind.VECTOR else MediaKind.IMAGE
            font != null -> MediaKind.FONT
            audioStreams.isNotEmpty() -> MediaKind.AUDIO
            subtitleStreams.isNotEmpty() -> MediaKind.SUBTITLE
            else -> MediaKind.OTHER
        }

    /** Sum of stream bitrates; null when any stream lacks one. */
    fun summedStreamBitrateBps(): Long? {
        val relevant = streams.filter { it.kind == StreamKind.VIDEO || it.kind == StreamKind.AUDIO }
        if (relevant.isEmpty()) return null
        if (relevant.any { it.bitrateBps == null }) return null
        return relevant.sumOf { it.bitrateBps!! }
    }

    /** Container overhead ratio: (overall - streams) / overall. */
    fun containerOverheadRatio(): Double? {
        val overall = overallBitrateBps ?: return null
        val summed = summedStreamBitrateBps() ?: return null
        if (overall <= 0) return null
        return (overall - summed).toDouble() / overall
    }

    /** Expected file size from overall bitrate and duration. */
    fun expectedSizeBytes(): Long? {
        val bitrate = overallBitrateBps ?: return null
        val duration = durationMs ?: return null
        return bitrate * duration / 8000
    }

    fun validate(): ValidationReport {
        val issues = IssueCollector()
        if (containerFormat.isBlank()) {
            issues.warning("probe.container", "containerFormat", "blank container format")
        }
        if (sizeBytes < 0) issues.error("probe.size", "sizeBytes", "negative size")
        if (durationMs != null && durationMs < 0) {
            issues.error("probe.duration", "durationMs", "negative duration")
        }
        if (streams.isEmpty() && image == null && font == null) {
            issues.error("probe.empty", "streams", "probe found no streams")
        }
        val indexes = streams.map { it.index }
        if (indexes.size != indexes.toSet().size) {
            issues.error("probe.index.duplicate", "streams", "duplicate stream indexes")
        }
        for (video in videoStreams) {
            validateVideo(video, issues)
        }
        for (audio in audioStreams) {
            validateAudio(audio, issues)
        }
        val expected = expectedSizeBytes()
        if (expected != null && sizeBytes > 0) {
            val ratio = sizeBytes.toDouble() / expected
            if (ratio < 0.5 || ratio > 2.0) {
                issues.warning(
                    "probe.size.mismatch",
                    "sizeBytes",
                    "size $sizeBytes far from bitrate-implied $expected",
                )
            }
        }
        val overhead = containerOverheadRatio()
        if (overhead != null && (overhead < -0.05 || overhead > 0.5)) {
            issues.warning(
                "probe.overhead",
                "overallBitrateBps",
                "implausible container overhead ${"%.2f".format(overhead)}",
            )
        }
        if (image != null) {
            if (image.bitDepth !in setOf(1, 2, 4, 8, 10, 12, 16, 32)) {
                issues.warning("probe.image.depth", "image.bitDepth", "unusual bit depth ${image.bitDepth}")
            }
            if (image.frameCount < 1) {
                issues.error("probe.image.frames", "image.frameCount", "frame count below 1")
            }
            if (image.isAnimated && image.frameCount == 1) {
                issues.warning("probe.image.animated", "image", "marked animated with one frame")
            }
        }
        if (font != null) {
            if (font.familyName.isBlank()) {
                issues.error("probe.font.family", "font.familyName", "blank family name")
            }
            if (font.weight !in 1..1000) {
                issues.warning("probe.font.weight", "font.weight", "weight out of range")
            }
            if (font.unitsPerEm <= 0) {
                issues.error("probe.font.upem", "font.unitsPerEm", "unitsPerEm must be positive")
            }
        }
        return issues.build()
    }

    private fun validateVideo(
        video: VideoStream,
        issues: IssueCollector,
    ) {
        val field = "streams[${video.index}]"
        if (video.dimensions.width % 2 != 0 || video.dimensions.height % 2 != 0) {
            val codec = video.codec.lowercase()
            if (codec in setOf("h264", "hevc", "h265", "vp9", "av1")) {
                issues.warning(
                    "probe.video.odd-dimensions",
                    field,
                    "odd dimensions ${video.dimensions} for codec $codec",
                )
            }
        }
        val fps = video.frameRate.value
        if (fps <= 0) issues.error("probe.video.fps", field, "non-positive frame rate")
        if (fps > 480) issues.warning("probe.video.fps.high", field, "frame rate $fps looks wrong")
        val avg = video.averageFrameRate?.value
        if (avg != null && fps > 0 && abs(avg - fps) / fps > 0.05) {
            issues.info(
                "probe.video.vfr",
                field,
                "average fps $avg differs from nominal $fps (variable frame rate?)",
            )
        }
        if (video.bitDepth !in setOf(8, 10, 12)) {
            issues.warning("probe.video.depth", field, "unusual bit depth ${video.bitDepth}")
        }
        if (video.rotationDegrees % 90 != 0) {
            issues.warning("probe.video.rotation", field, "rotation not a multiple of 90")
        }
        val bpp = video.bitsPerPixelPerFrame()
        if (bpp != null && bpp < 0.01) {
            issues.warning("probe.video.bitrate.low", field, "very low bits/pixel/frame: $bpp")
        }
        if (bpp != null && bpp > 4.0) {
            issues.info("probe.video.bitrate.high", field, "very high bits/pixel/frame: $bpp")
        }
    }

    private fun validateAudio(
        audio: AudioStream,
        issues: IssueCollector,
    ) {
        val field = "streams[${audio.index}]"
        if (audio.sampleRateHz !in
            setOf(
                8000,
                11025,
                16000,
                22050,
                32000,
                44100,
                48000,
                88200,
                96000,
                176400,
                192000,
            )
        ) {
            issues.warning(
                "probe.audio.rate",
                field,
                "unusual sample rate ${audio.sampleRateHz}",
            )
        }
        if (audio.channels <= 0) issues.error("probe.audio.channels", field, "no channels")
        if (audio.channels > 8) issues.warning("probe.audio.channels.high", field, "many channels")
        if (audio.layout.channels != 0 && audio.layout.channels != audio.channels) {
            issues.warning("probe.audio.layout", field, "layout disagrees with channel count")
        }
        val loudness = audio.integratedLoudnessLufs
        if (loudness != null && (loudness > 0 || loudness < -70)) {
            issues.warning("probe.audio.loudness", field, "implausible loudness $loudness LUFS")
        }
        val peak = audio.truePeakDbtp
        if (peak != null && peak > 0.5) {
            issues.warning("probe.audio.peak", field, "true peak above full scale: $peak dBTP")
        }
    }
}

/** Difference summary between two probes of (supposedly) the same asset. */
data class ProbeDiff(
    val durationDeltaMs: Long?,
    val sizeDeltaBytes: Long,
    val addedStreams: List<Int>,
    val removedStreams: List<Int>,
    val changedFields: List<String>,
) {
    val isIdentical: Boolean
        get() =
            (durationDeltaMs ?: 0L) == 0L &&
                sizeDeltaBytes == 0L &&
                addedStreams.isEmpty() &&
                removedStreams.isEmpty() &&
                changedFields.isEmpty()
}

object ProbeComparison {
    fun diff(
        before: MediaProbe,
        after: MediaProbe,
    ): ProbeDiff {
        val changed = ArrayList<String>()
        if (before.containerFormat != after.containerFormat) {
            changed.add("container: ${before.containerFormat} -> ${after.containerFormat}")
        }
        val beforeVideo = before.primaryVideo
        val afterVideo = after.primaryVideo
        if (beforeVideo != null && afterVideo != null) {
            if (beforeVideo.codec != afterVideo.codec) {
                changed.add("video codec: ${beforeVideo.codec} -> ${afterVideo.codec}")
            }
            if (beforeVideo.dimensions != afterVideo.dimensions) {
                changed.add("dimensions: ${beforeVideo.dimensions} -> ${afterVideo.dimensions}")
            }
            if (abs(beforeVideo.frameRate.value - afterVideo.frameRate.value) > 0.01) {
                changed.add(
                    "fps: ${beforeVideo.frameRate.fpsLabel()} -> ${afterVideo.frameRate.fpsLabel()}",
                )
            }
            if (beforeVideo.bitDepth != afterVideo.bitDepth) {
                changed.add("bit depth: ${beforeVideo.bitDepth} -> ${afterVideo.bitDepth}")
            }
        } else if ((beforeVideo == null) != (afterVideo == null)) {
            changed.add("video stream presence changed")
        }
        val beforeAudio = before.primaryAudio
        val afterAudio = after.primaryAudio
        if (beforeAudio != null && afterAudio != null) {
            if (beforeAudio.codec != afterAudio.codec) {
                changed.add("audio codec: ${beforeAudio.codec} -> ${afterAudio.codec}")
            }
            if (beforeAudio.sampleRateHz != afterAudio.sampleRateHz) {
                changed.add("sample rate: ${beforeAudio.sampleRateHz} -> ${afterAudio.sampleRateHz}")
            }
            if (beforeAudio.channels != afterAudio.channels) {
                changed.add("channels: ${beforeAudio.channels} -> ${afterAudio.channels}")
            }
        } else if ((beforeAudio == null) != (afterAudio == null)) {
            changed.add("audio stream presence changed")
        }
        val beforeIndexes = before.streams.map { it.index }.toSet()
        val afterIndexes = after.streams.map { it.index }.toSet()
        return ProbeDiff(
            durationDeltaMs =
                if (before.durationMs != null && after.durationMs != null) {
                    after.durationMs - before.durationMs
                } else {
                    null
                },
            sizeDeltaBytes = after.sizeBytes - before.sizeBytes,
            addedStreams = (afterIndexes - beforeIndexes).sorted(),
            removedStreams = (beforeIndexes - afterIndexes).sorted(),
            changedFields = changed,
        )
    }
}

/**
 * Parser for `ffprobe -of json -show_format -show_streams` output.
 * Tolerant of missing fields; strict about the top-level shape.
 */
object FfprobeJsonParser {
    fun parse(
        jsonText: String,
        probedAtMs: Long = 0,
    ): AssetResult<MediaProbe> {
        val root =
            MiniJson.parseOrNull(jsonText).asJsonObject()
                ?: return AssetResult.err(AssetErrorCode.PARSE_ERROR, "ffprobe output is not a JSON object")
        val format = root["format"].asJsonObject() ?: emptyMap()
        val streams = ArrayList<MediaStream>()
        var image: ImageInfo? = null
        for (streamJson in root.jsonObjectList("streams")) {
            val kind = streamJson.jsonString("codec_type")?.lowercase()
            when (kind) {
                "video" -> {
                    val video = parseVideoStream(streamJson)
                    if (video != null) {
                        streams.add(video)
                        // Attached pictures arrive as video streams with a
                        // disposition flag; keep them out of the image slot.
                        val disposition = streamJson["disposition"].asJsonObject()
                        val attached = disposition?.jsonLong("attached_pic") == 1L
                        if (attached && image == null) {
                            image =
                                ImageInfo(
                                    dimensions = video.dimensions,
                                    format = video.codec,
                                    bitDepth = video.bitDepth,
                                )
                        }
                    }
                }
                "audio" -> parseAudioStream(streamJson)?.let { streams.add(it) }
                "subtitle" -> streams.add(parseSubtitleStream(streamJson))
                else -> Unit // data/attachment streams are not modelled
            }
        }
        val durationSeconds =
            format.jsonDouble("duration")
                ?: root.jsonObjectList("streams").firstNotNullOfOrNull { it.jsonDouble("duration") }
        val tags = LinkedHashMap<String, String>()
        format["tags"].asJsonObject()?.forEach { (k, v) ->
            if (v is String) tags[k.lowercase()] = v
        }
        val probe =
            MediaProbe(
                containerFormat = format.jsonString("format_name")?.substringBefore(',') ?: "",
                durationMs = durationSeconds?.let { (it * 1000).roundToLong() },
                sizeBytes = format.jsonLong("size") ?: 0L,
                overallBitrateBps = format.jsonLong("bit_rate"),
                streams = streams,
                image = image,
                tags = tags,
                probedWith = "ffprobe",
                probedAtMs = probedAtMs,
            )
        return AssetResult.ok(probe)
    }

    private fun parseVideoStream(json: Map<String, Any?>): VideoStream? {
        val width = json.jsonLong("width")?.toInt() ?: return null
        val height = json.jsonLong("height")?.toInt() ?: return null
        if (width <= 0 || height <= 0) return null
        val codedWidth = json.jsonLong("coded_width")?.toInt()
        val codedHeight = json.jsonLong("coded_height")?.toInt()
        val fps =
            json.jsonString("r_frame_rate")?.let { Rational.parse(it) }
                ?: Rational.of(0, 1)
        val avgFps = json.jsonString("avg_frame_rate")?.let { Rational.parse(it) }
        val tags = json["tags"].asJsonObject() ?: emptyMap()
        val disposition = json["disposition"].asJsonObject() ?: emptyMap()
        return VideoStream(
            index = json.jsonLong("index")?.toInt() ?: 0,
            codec = json.jsonString("codec_name") ?: "unknown",
            profile = json.jsonString("profile"),
            level = json.jsonLong("level")?.toString(),
            dimensions = Dimensions(width, height),
            codedDimensions =
                if (codedWidth != null &&
                    codedHeight != null &&
                    codedWidth > 0 &&
                    codedHeight > 0
                ) {
                    Dimensions(codedWidth, codedHeight)
                } else {
                    null
                },
            frameRate = if (fps.numerator == 0L && avgFps != null) avgFps else fps,
            averageFrameRate = avgFps,
            pixelFormat = json.jsonString("pix_fmt") ?: "",
            bitDepth = bitDepthFromPixelFormat(json.jsonString("pix_fmt") ?: ""),
            colorSpace = colorSpaceFrom(json.jsonString("color_space")),
            transfer = transferFrom(json.jsonString("color_transfer")),
            scanType =
                when (json.jsonString("field_order")?.lowercase()) {
                    "tt", "tb" -> ScanType.INTERLACED_TFF
                    "bb", "bt" -> ScanType.INTERLACED_BFF
                    "progressive" -> ScanType.PROGRESSIVE
                    else -> ScanType.UNKNOWN
                },
            rotationDegrees = rotationFrom(json),
            sampleAspectRatio =
                json
                    .jsonString("sample_aspect_ratio")
                    ?.let { Rational.parse(it.replace(':', '/')) } ?: Rational.of(1, 1),
            bitrateBps = json.jsonLong("bit_rate"),
            frameCount = json.jsonLong("nb_frames"),
            hasAlpha =
                (json.jsonString("pix_fmt") ?: "").contains("a") &&
                    (json.jsonString("pix_fmt") ?: "").startsWith("yuva"),
            language = tags.jsonString("language"),
            title = tags.jsonString("title"),
            isDefault = disposition.jsonLong("default") == 1L,
        )
    }

    private fun parseAudioStream(json: Map<String, Any?>): AudioStream? {
        val sampleRate = json.jsonLong("sample_rate")?.toInt() ?: return null
        val channels = json.jsonLong("channels")?.toInt() ?: 0
        val tags = json["tags"].asJsonObject() ?: emptyMap()
        val disposition = json["disposition"].asJsonObject() ?: emptyMap()
        return AudioStream(
            index = json.jsonLong("index")?.toInt() ?: 0,
            codec = json.jsonString("codec_name") ?: "unknown",
            sampleRateHz = sampleRate,
            channels = channels,
            layout =
                json
                    .jsonString("channel_layout")
                    ?.let { AudioChannelLayout.parse(it) }
                    ?: AudioChannelLayout.fromChannels(channels),
            bitDepth =
                json.jsonLong("bits_per_sample")?.toInt()?.takeIf { it > 0 }
                    ?: bitDepthFromSampleFormat(json.jsonString("sample_fmt") ?: ""),
            bitrateBps = json.jsonLong("bit_rate"),
            language = tags.jsonString("language"),
            title = tags.jsonString("title"),
            isDefault = disposition.jsonLong("default") == 1L,
        )
    }

    private fun parseSubtitleStream(json: Map<String, Any?>): SubtitleStream {
        val tags = json["tags"].asJsonObject() ?: emptyMap()
        val disposition = json["disposition"].asJsonObject() ?: emptyMap()
        return SubtitleStream(
            index = json.jsonLong("index")?.toInt() ?: 0,
            codec = json.jsonString("codec_name") ?: "unknown",
            language = tags.jsonString("language"),
            title = tags.jsonString("title"),
            isForced = disposition.jsonLong("forced") == 1L,
            isHearingImpaired = disposition.jsonLong("hearing_impaired") == 1L,
            isDefault = disposition.jsonLong("default") == 1L,
        )
    }

    private fun rotationFrom(json: Map<String, Any?>): Int {
        val tags = json["tags"].asJsonObject()
        tags?.jsonString("rotate")?.toIntOrNull()?.let { return ((it % 360) + 360) % 360 }
        for (sideData in json.jsonObjectList("side_data_list")) {
            val rotation = sideData.jsonLong("rotation")?.toInt()
            if (rotation != null) return ((rotation % 360) + 360) % 360
        }
        return 0
    }

    fun bitDepthFromPixelFormat(pixFmt: String): Int {
        val fmt = pixFmt.lowercase()
        return when {
            fmt.contains("p16") || fmt.contains("16le") || fmt.contains("16be") -> 16
            fmt.contains("p12") -> 12
            fmt.contains("p10") || fmt.contains("10le") -> 10
            fmt.contains("p9") -> 9
            else -> 8
        }
    }

    fun bitDepthFromSampleFormat(sampleFmt: String): Int? =
        when (sampleFmt.lowercase()) {
            "u8", "u8p" -> 8
            "s16", "s16p" -> 16
            "s32", "s32p" -> 32
            "flt", "fltp" -> 32
            "dbl", "dblp" -> 64
            else -> null
        }

    fun colorSpaceFrom(raw: String?): ColorSpace =
        when (raw?.lowercase()) {
            "bt709" -> ColorSpace.BT709
            "bt2020nc", "bt2020c", "bt2020" -> ColorSpace.BT2020
            "smpte170m", "bt470bg", "fcc" -> ColorSpace.BT601
            "rgb", "srgb" -> ColorSpace.SRGB
            else -> ColorSpace.UNKNOWN
        }

    fun transferFrom(raw: String?): TransferFunction =
        when (raw?.lowercase()) {
            "smpte2084" -> TransferFunction.PQ
            "arib-std-b67" -> TransferFunction.HLG
            "linear" -> TransferFunction.LINEAR
            "bt709", "iec61966-2-1", "gamma22", "gamma28" -> TransferFunction.SDR
            else -> TransferFunction.UNKNOWN
        }
}

/** Loudness and level math shared by probe validation and planning. */
object AudioMath {
    /** Decibels from a linear amplitude ratio. */
    fun amplitudeToDb(amplitude: Double): Double {
        if (amplitude <= 0) return Double.NEGATIVE_INFINITY
        return 20.0 * log10(amplitude)
    }

    fun dbToAmplitude(db: Double): Double = Math.pow(10.0, db / 20.0)

    /** RMS level in dBFS of normalized samples in [-1, 1]. */
    fun rmsDbfs(samples: DoubleArray): Double {
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (sample in samples) sum += sample * sample
        val rms = kotlin.math.sqrt(sum / samples.size)
        return amplitudeToDb(rms)
    }

    fun peakDbfs(samples: DoubleArray): Double {
        if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
        return amplitudeToDb(samples.maxOf { abs(it) })
    }

    /** Crest factor (peak minus RMS) in dB. */
    fun crestFactorDb(samples: DoubleArray): Double = peakDbfs(samples) - rmsDbfs(samples)

    /** Sample count for a duration at a sample rate. */
    fun samplesForDuration(
        durationMs: Long,
        sampleRateHz: Int,
    ): Long = durationMs * sampleRateHz / 1000

    /** Duration in ms for a sample count. */
    fun durationForSamples(
        samples: Long,
        sampleRateHz: Int,
    ): Long {
        require(sampleRateHz > 0) { "sample rate must be positive" }
        return samples * 1000 / sampleRateHz
    }
}
