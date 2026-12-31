package com.rotalex.videostudio.core.engine.engine2.encode

import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import com.rotalex.videostudio.core.engine.engine2.core.Validator

/**
 * Encode profiles and segment planning.
 *
 * A profile is part of CAS identity (encoderProfile in the key), so profile
 * definitions are versioned and validated strictly: two profiles with the
 * same id must produce the same bytes, therefore every parameter that can
 * change output is an explicit field here, never an encoder default.
 */

enum class VideoCodec(
    val code: String,
    val containerExt: String,
) {
    H264("h264", "mp4"),
    H265("h265", "mp4"),
    VP9("vp9", "webm"),
    AV1("av1", "mp4"),
    PRORES("prores", "mov"),
    ;

    companion object {
        fun fromCode(code: String): VideoCodec? = entries.firstOrNull { it.code == code }
    }
}

enum class RateControl { CBR, VBR, CRF, LOSSLESS }

data class EncodeProfile(
    val id: String,
    val version: Int,
    val codec: VideoCodec,
    val rateControl: RateControl,
    val targetBitrateKbps: Int,
    val maxBitrateKbps: Int,
    val crf: Int,
    val gopFrames: Int,
    val bFrames: Int,
    val preset: String,
    val audioCodec: String,
    val audioBitrateKbps: Int,
    val audioSampleRate: Int,
) {
    fun validate(): List<String> {
        val v =
            Validator()
                .check(id.isNotBlank(), "profile id blank")
                .check(version >= 1, "profile version < 1")
                .check(gopFrames in 1..600, "gopFrames out of [1,600]: $gopFrames")
                .check(bFrames in 0..16, "bFrames out of [0,16]: $bFrames")
                .check(audioSampleRate in setOf(22050, 44100, 48000, 96000), "audioSampleRate unsupported: $audioSampleRate")
        when (rateControl) {
            RateControl.CBR, RateControl.VBR -> {
                v.check(targetBitrateKbps in 100..200_000, "targetBitrateKbps out of range: $targetBitrateKbps")
                v.check(maxBitrateKbps >= targetBitrateKbps, "maxBitrate below target")
            }
            RateControl.CRF -> v.check(crf in 0..51, "crf out of [0,51]: $crf")
            RateControl.LOSSLESS -> v.check(crf == 0, "lossless requires crf=0")
        }
        if (codec == VideoCodec.PRORES) {
            v.check(
                rateControl == RateControl.LOSSLESS || rateControl == RateControl.VBR,
                "prores does not support $rateControl",
            )
        }
        return v.problems()
    }

    /** Canonical identity string; feeds the CAS encoderProfile field via id+version. */
    fun identity(): String = "$id-v$version"

    /** Rough bytes for a duration: video + audio at target rates. */
    fun estimatedBytes(durationMillis: Long): Long {
        val videoKbps =
            when (rateControl) {
                RateControl.CRF, RateControl.LOSSLESS -> targetBitrateKbps // nominal
                else -> targetBitrateKbps
            }
        val totalKbps = videoKbps + audioBitrateKbps
        return totalKbps.toLong() * 1000L * durationMillis / 8L / 1000L
    }

    companion object {
        val H264_REEL =
            EncodeProfile(
                id = "h264-reel",
                version = 1,
                codec = VideoCodec.H264,
                rateControl = RateControl.VBR,
                targetBitrateKbps = 12_000,
                maxBitrateKbps = 16_000,
                crf = 18,
                gopFrames = 60,
                bFrames = 2,
                preset = "medium",
                audioCodec = "aac",
                audioBitrateKbps = 192,
                audioSampleRate = 48000,
            )
        val H264_DRAFT =
            EncodeProfile(
                id = "h264-draft",
                version = 1,
                codec = VideoCodec.H264,
                rateControl = RateControl.CRF,
                targetBitrateKbps = 4_000,
                maxBitrateKbps = 8_000,
                crf = 26,
                gopFrames = 60,
                bFrames = 0,
                preset = "veryfast",
                audioCodec = "aac",
                audioBitrateKbps = 128,
                audioSampleRate = 44100,
            )
        val VP9_WEB =
            EncodeProfile(
                id = "vp9-web",
                version = 1,
                codec = VideoCodec.VP9,
                rateControl = RateControl.CRF,
                targetBitrateKbps = 8_000,
                maxBitrateKbps = 12_000,
                crf = 30,
                gopFrames = 120,
                bFrames = 0,
                preset = "good",
                audioCodec = "opus",
                audioBitrateKbps = 160,
                audioSampleRate = 48000,
            )
        val PRORES_MASTER =
            EncodeProfile(
                id = "prores-master",
                version = 1,
                codec = VideoCodec.PRORES,
                rateControl = RateControl.LOSSLESS,
                targetBitrateKbps = 200_000,
                maxBitrateKbps = 200_000,
                crf = 0,
                gopFrames = 1,
                bFrames = 0,
                preset = "standard",
                audioCodec = "pcm",
                audioBitrateKbps = 2304,
                audioSampleRate = 48000,
            )
        val BUILTINS: List<EncodeProfile> = listOf(H264_REEL, H264_DRAFT, VP9_WEB, PRORES_MASTER)
    }
}

class EncodeProfileRegistry {
    private val profiles = LinkedHashMap<String, EncodeProfile>()

    init {
        EncodeProfile.BUILTINS.forEach { profiles[it.identity()] = it }
    }

    fun register(profile: EncodeProfile): Outcome<EncodeProfile> {
        val problems = profile.validate()
        if (problems.isNotEmpty()) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.InvalidInput(
                    "encode_profile",
                    problems.joinToString("; "),
                ),
            )
        }
        val existing = profiles[profile.identity()]
        if (existing != null && existing != profile) {
            // Same identity, different parameters would poison CAS identity.
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    profile.identity(),
                    "identical parameters",
                    "different parameters under same identity",
                ),
            )
        }
        profiles[profile.identity()] = profile
        return Outcome.ok(profile)
    }

    fun get(identity: String): EncodeProfile? = profiles[identity]

    fun all(): List<EncodeProfile> = profiles.values.sortedBy { it.identity() }
}

/** One independently decodable encoded segment (starts at a keyframe). */
data class EncodeSegment(
    val index: Int,
    val range: FrameRange,
    val profile: EncodeProfile,
    val canvas: Canvas,
    val density: Density,
    val frameRate: FrameRate,
) {
    val frames: Long get() = range.length
    val durationMillis: Long get() = frameRate.durationMicros(frames) / 1000
    val estimatedBytes: Long get() = profile.estimatedBytes(durationMillis)
    val pixelWidth: Int get() = canvas.pixelWidth(density)
    val pixelHeight: Int get() = canvas.pixelHeight(density)

    /** Keyframe alignment: segment start must be a GOP multiple (or frame 0). */
    val keyframeAligned: Boolean
        get() = range.start == 0L || range.start % profile.gopFrames == 0L
}

object SegmentPlanner {
    /**
     * Plan segments for a render: chunk ranges snapped so every segment
     * starts on a GOP boundary. The final segment may be short.
     */
    fun plan(
        total: FrameRange,
        profile: EncodeProfile,
        canvas: Canvas,
        density: Density,
        frameRate: FrameRate,
        targetSegmentFrames: Long,
    ): List<EncodeSegment> {
        require(targetSegmentFrames > 0)
        if (total.isEmpty) return emptyList()
        val gop = profile.gopFrames.toLong()
        // Segment length: target rounded up to a GOP multiple.
        val segmentLength = ((targetSegmentFrames + gop - 1) / gop) * gop
        val segments = mutableListOf<EncodeSegment>()
        var start = total.start
        while (start < total.endExclusive) {
            val end = minOf(total.endExclusive, start + segmentLength)
            segments += EncodeSegment(segments.size, FrameRange(start, end), profile, canvas, density, frameRate)
            start = end
        }
        return segments
    }

    fun totalEstimatedBytes(segments: List<EncodeSegment>): Long = segments.sumOf { it.estimatedBytes }

    fun validate(
        segments: List<EncodeSegment>,
        total: FrameRange,
    ): List<String> {
        val problems = mutableListOf<String>()
        if (segments.isEmpty()) {
            if (!total.isEmpty) problems += "no segments for non-empty range"
            return problems
        }
        if (segments.first().range.start != total.start) problems += "first segment does not start at range start"
        if (segments.last().range.endExclusive != total.endExclusive) problems += "last segment does not end at range end"
        segments.forEachIndexed { i, segment ->
            if (i > 0 && segment.range.start != segments[i - 1].range.endExclusive) {
                problems += "gap/overlap before segment $i"
            }
            if (!segment.keyframeAligned) problems += "segment $i not keyframe aligned"
        }
        return problems
    }
}

/**
 * Bitrate ladder for adaptive renditions: renditions derived from the
 * master by density steps, each with its own CAS identity via density +
 * profile. Ladder is monotonic: higher density never gets lower bitrate.
 */
data class LadderRung(
    val density: Density,
    val profile: EncodeProfile,
    val label: String,
)

object BitrateLadder {
    fun verticalReelLadder(): List<LadderRung> =
        listOf(
            LadderRung(Density.of(1, 3), EncodeProfile.H264_DRAFT.copy(id = "h264-360p"), "360p"),
            LadderRung(Density.of(1, 2), EncodeProfile.H264_DRAFT.copy(id = "h264-540p", targetBitrateKbps = 6_000), "540p"),
            LadderRung(Density.X1, EncodeProfile.H264_REEL, "1080p"),
            LadderRung(Density.X2, EncodeProfile.H264_REEL.copy(id = "h264-4k", targetBitrateKbps = 35_000, maxBitrateKbps = 45_000), "4k"),
        )

    fun validate(ladder: List<LadderRung>): List<String> {
        val problems = mutableListOf<String>()
        val sorted = ladder.sortedBy { it.density }
        for (i in 1 until sorted.size) {
            if (sorted[i].profile.targetBitrateKbps < sorted[i - 1].profile.targetBitrateKbps) {
                problems += "bitrate decreases at rung ${sorted[i].label}"
            }
            if (sorted[i].density == sorted[i - 1].density) {
                problems += "duplicate density at rung ${sorted[i].label}"
            }
        }
        ladder.forEach { rung ->
            problems += rung.profile.validate().map { "${rung.label}: $it" }
        }
        return problems
    }

    /** Pick the rung closest to a requested density without exceeding a byte budget. */
    fun pick(
        ladder: List<LadderRung>,
        requested: Density,
        durationMillis: Long,
        maxBytes: Long,
    ): LadderRung? {
        val affordable = ladder.filter { it.profile.estimatedBytes(durationMillis) <= maxBytes }
        if (affordable.isEmpty()) return null
        return affordable.minWithOrNull(
            compareBy<LadderRung> { kotlin.math.abs(it.density.scale.toDouble() - requested.scale.toDouble()) }
                .thenBy { it.density },
        )
    }
}

/** Rational aspect-fit helper used when a profile constrains dimensions. */
object DimensionFit {
    fun fitWithin(
        canvas: Canvas,
        maxWidth: Int,
        maxHeight: Int,
    ): Canvas {
        require(maxWidth >= 16 && maxHeight >= 16)
        if (canvas.width <= maxWidth && canvas.height <= maxHeight) return canvas
        val scaleW = Rational(maxWidth.toLong(), canvas.width.toLong())
        val scaleH = Rational(maxHeight.toLong(), canvas.height.toLong())
        val scale = minOf(scaleW, scaleH)
        val w = (Rational.of(canvas.width.toLong()) * scale).floorToLong().toInt().coerceAtLeast(16)
        val h = (Rational.of(canvas.height.toLong()) * scale).floorToLong().toInt().coerceAtLeast(16)
        // Encoders want even dimensions for chroma subsampling.
        return Canvas(even(w), even(h))
    }

    fun even(value: Int): Int = if (value % 2 == 0) value else value - 1
}
