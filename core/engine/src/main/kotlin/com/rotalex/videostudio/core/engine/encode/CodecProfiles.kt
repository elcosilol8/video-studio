package com.rotalex.videostudio.core.engine.encode

/**
 * Codec profiles as data (idea 72): x264 and SVT-AV1 presets, rate control
 * and GOP policy, with relative speed factors for estimation. Nothing here
 * spawns a process; profiles render to ffmpeg argument vectors and to a
 * stable fingerprint string for CAS identity.
 */

/** x264 preset with relative encode-time factor (medium = 1.0). */
public data class X264Preset(
    public val name: String,
    public val relativeTimeFactor: Double,
) {
    init {
        require(name.isNotBlank()) { "name required" }
        require(relativeTimeFactor > 0.0) { "factor must be positive" }
    }
}

/** x264 preset catalog, fastest to slowest. */
public object X264Presets {
    public val ULTRAFAST: X264Preset = X264Preset("ultrafast", 0.18)
    public val SUPERFAST: X264Preset = X264Preset("superfast", 0.28)
    public val VERYFAST: X264Preset = X264Preset("veryfast", 0.42)
    public val FASTER: X264Preset = X264Preset("faster", 0.55)
    public val FAST: X264Preset = X264Preset("fast", 0.7)
    public val MEDIUM: X264Preset = X264Preset("medium", 1.0)
    public val SLOW: X264Preset = X264Preset("slow", 1.9)
    public val SLOWER: X264Preset = X264Preset("slower", 3.2)
    public val VERYSLOW: X264Preset = X264Preset("veryslow", 5.5)
    public val PLACEBO: X264Preset = X264Preset("placebo", 11.0)

    /** All presets, fastest first. */
    public val ALL: List<X264Preset> =
        listOf(
            ULTRAFAST,
            SUPERFAST,
            VERYFAST,
            FASTER,
            FAST,
            MEDIUM,
            SLOW,
            SLOWER,
            VERYSLOW,
            PLACEBO,
        )

    /** Lookup by name, null when unknown. */
    public fun byName(name: String): X264Preset? = ALL.firstOrNull { it.name == name.lowercase() }
}

/**
 * SVT-AV1 preset: integer 0 (slowest, best quality) to 13 (fastest).
 * Relative time modeled exponentially; calibrated order-of-magnitude only.
 */
public data class SvtAv1Preset(
    public val value: Int,
) {
    init {
        require(value in 0..13) { "SVT-AV1 preset must be in 0..13" }
    }

    /** Relative encode-time factor versus preset 8. */
    public val relativeTimeFactor: Double get() = Math.pow(1.55, (8 - value).toDouble())

    /** True for presets practical for interactive/draft work. */
    public val isFast: Boolean get() = value >= 8

    public companion object {
        /** Draft-grade SVT preset. */
        public val DRAFT: SvtAv1Preset = SvtAv1Preset(10)

        /** Final-grade SVT preset. */
        public val FINAL: SvtAv1Preset = SvtAv1Preset(6)

        /** Master-grade SVT preset. */
        public val MASTER: SvtAv1Preset = SvtAv1Preset(4)
    }
}

/** Rate-control mode for one encode rung. */
public sealed interface RateControl {
    /** Constant rate factor / constant quality. */
    public data class Crf(
        public val value: Int,
    ) : RateControl {
        init {
            require(value in 0..63) { "CRF must be in 0..63" }
        }
    }

    /** Target bitrate with VBV ceiling, bits per second. */
    public data class Bitrate(
        public val bitsPerSecond: Long,
        public val maxBitsPerSecond: Long,
        public val bufferBits: Long,
    ) : RateControl {
        init {
            require(bitsPerSecond > 0L) { "bitrate must be positive" }
            require(maxBitsPerSecond >= bitsPerSecond) { "VBV max below target" }
            require(bufferBits > 0L) { "VBV buffer must be positive" }
        }
    }

    /** Lossless (CRF 0 equivalent, explicit intent). */
    public data object Lossless : RateControl

    /** Stable identity string for fingerprints. */
    public val identity: String
        get() =
            when (this) {
                is Crf -> "crf:$value"
                is Bitrate -> "br:$bitsPerSecond/$maxBitsPerSecond/$bufferBits"
                Lossless -> "lossless"
            }
}

/** Codec choice for one rung. */
public enum class VideoCodec(
    public val ffmpegEncoder: String,
    public val containerExtension: String,
) {
    H264_X264("libx264", "mp4"),
    AV1_SVT("libsvtav1", "mp4"),
    H265_X265("libx265", "mp4"),
    VP9("libvpx-vp9", "webm"),
}

/** Complete encode profile for one ladder rung. */
public data class EncodeProfile(
    public val codec: VideoCodec,
    public val x264Preset: X264Preset? = null,
    public val svtPreset: SvtAv1Preset? = null,
    public val rateControl: RateControl,
    public val gopSize: Int = 60,
    public val bFrames: Int = 3,
    public val pixelFormat: String = "yuv420p",
    public val profileName: String = "high",
    public val levelName: String = "4.2",
    public val tune: String = "",
) {
    init {
        require(gopSize > 0) { "gopSize must be positive" }
        require(bFrames in 0..16) { "bFrames must be in 0..16" }
        require(pixelFormat.isNotBlank()) { "pixelFormat required" }
        when (codec) {
            VideoCodec.H264_X264 -> require(x264Preset != null) { "x264 profile needs an x264 preset" }
            VideoCodec.AV1_SVT -> require(svtPreset != null) { "SVT-AV1 profile needs an SVT preset" }
            else -> Unit
        }
    }

    /** Relative encode-time factor versus x264 medium at same resolution. */
    public val relativeTimeFactor: Double
        get() =
            when (codec) {
                VideoCodec.H264_X264 -> x264Preset!!.relativeTimeFactor
                VideoCodec.AV1_SVT -> 2.6 * svtPreset!!.relativeTimeFactor
                VideoCodec.H265_X265 -> 2.2 * (x264Preset?.relativeTimeFactor ?: 1.0)
                VideoCodec.VP9 -> 3.0
            }

    /** Stable fingerprint: every field that changes output bytes. */
    public val fingerprint: String
        get() =
            listOf(
                codec.name,
                x264Preset?.name ?: "-",
                svtPreset?.value?.toString() ?: "-",
                rateControl.identity,
                gopSize.toString(),
                bFrames.toString(),
                pixelFormat,
                profileName,
                levelName,
                tune,
            ).joinToString("|")

    /**
     * ffmpeg encode arguments as data. GOP policy is explicit: fixed GOP,
     * scene-cut keyframes off, so segment boundaries stay exact.
     */
    public fun ffmpegArguments(): List<String> {
        val args = mutableListOf("-c:v", codec.ffmpegEncoder)
        when (codec) {
            VideoCodec.H264_X264 -> {
                args.add("-preset")
                args.add(x264Preset!!.name)
            }
            VideoCodec.AV1_SVT -> {
                args.add("-preset")
                args.add(svtPreset!!.value.toString())
            }
            VideoCodec.H265_X265 -> {
                args.add("-preset")
                args.add(x264Preset?.name ?: "medium")
            }
            VideoCodec.VP9 -> {
                args.add("-deadline")
                args.add("good")
                args.add("-cpu-used")
                args.add("2")
            }
        }
        when (val rc = rateControl) {
            is RateControl.Crf -> {
                args.add("-crf")
                args.add(rc.value.toString())
            }
            is RateControl.Bitrate -> {
                args.add("-b:v")
                args.add(rc.bitsPerSecond.toString())
                args.add("-maxrate")
                args.add(rc.maxBitsPerSecond.toString())
                args.add("-bufsize")
                args.add(rc.bufferBits.toString())
            }
            RateControl.Lossless -> {
                args.add("-crf")
                args.add("0")
            }
        }
        args.add("-g")
        args.add(gopSize.toString())
        args.add("-keyint_min")
        args.add(gopSize.toString())
        args.add("-sc_threshold")
        args.add("0")
        args.add("-bf")
        args.add(bFrames.toString())
        args.add("-pix_fmt")
        args.add(pixelFormat)
        if (codec == VideoCodec.H264_X264 || codec == VideoCodec.H265_X265) {
            args.add("-profile:v")
            args.add(profileName)
            args.add("-level:v")
            args.add(levelName)
        }
        if (tune.isNotBlank() && codec == VideoCodec.H264_X264) {
            args.add("-tune")
            args.add(tune)
        }
        return args
    }
}
