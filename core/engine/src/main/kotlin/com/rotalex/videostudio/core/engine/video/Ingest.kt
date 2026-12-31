package com.rotalex.videostudio.core.engine.video

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Normalized ingest contract (number 70, VideoLayer).
 *
 * Every source clip is normalized once, at ingest, into a mezzanine with
 * fixed properties: FFV1 (lossless, intra-only, deterministic decode),
 * constant frame rate, square pixels, explicit color metadata and a
 * frame index. Downstream layers then never guess: rotation is baked,
 * anamorphic SAR is resolved, VFR is resampled by the CFR plan, and the
 * manifest fingerprint identifies the normalized asset byte-for-byte at
 * the contract level. This file defines the contract, validates probes
 * against it and produces the normalization plan; executing the plan is
 * the encoder backend's job.
 */

/** Pixel formats the contract knows about. */
public enum class PixelFormat(
    public val bitDepth: Int,
    public val chromaSubsampling: String,
    public val hasAlpha: Boolean,
) {
    YUV420P(8, "4:2:0", false),
    YUV422P(8, "4:2:2", false),
    YUV444P(8, "4:4:4", false),
    YUV420P10(10, "4:2:0", false),
    YUV422P10(10, "4:2:2", false),
    YUV444P10(10, "4:4:4", false),
    YUVA444P10(10, "4:4:4", true),
    GRAY8(8, "mono", false),
    GRAY16(16, "mono", false),
    RGB24(8, "4:4:4", false),
    RGBA(8, "4:4:4", true),
    RGB48(16, "4:4:4", false),
    NV12(8, "4:2:0", false),
    P010(10, "4:2:0", false),
    ;

    /** Bytes per pixel averaged over chroma (for size estimates). */
    public val bytesPerPixel: Double
        get() {
            val bytesPerSample = if (bitDepth > 8) 2.0 else 1.0
            val samples =
                when (chromaSubsampling) {
                    "4:2:0" -> 1.5
                    "4:2:2" -> 2.0
                    "mono" -> 1.0
                    else -> if (hasAlpha) 4.0 else 3.0
                }
            return samples * bytesPerSample
        }
}

/** Color metadata carried by a stream (matrix/primaries/transfer/range). */
public data class ColorMetadata(
    public val matrix: String,
    public val primaries: String,
    public val transfer: String,
    public val range: String,
) {
    /** True when any field is unspecified/unknown. */
    public val isUnspecified: Boolean
        get() =
            listOf(matrix, primaries, transfer, range)
                .any {
                    it.isBlank() ||
                        it.equals("unknown", true) ||
                        it.equals("unspecified", true)
                }

    /** True for HDR10-style PQ signalling. */
    public val isPq: Boolean
        get() =
            transfer.equals("smpte2084", true) ||
                transfer.equals("pq", true)

    /** True for HLG signalling. */
    public val isHlg: Boolean
        get() =
            transfer.equals("arib-std-b67", true) ||
                transfer.equals("hlg", true)

    public companion object {
        /** BT.709 SDR, limited range: the SDR default. */
        public val BT709_LIMITED: ColorMetadata =
            ColorMetadata("bt709", "bt709", "bt709", "tv")

        /** BT.2020 PQ HDR, limited range. */
        public val BT2020_PQ: ColorMetadata =
            ColorMetadata("bt2020nc", "bt2020", "smpte2084", "tv")

        /** BT.2020 HLG HDR, limited range. */
        public val BT2020_HLG: ColorMetadata =
            ColorMetadata("bt2020nc", "bt2020", "arib-std-b67", "tv")

        /** sRGB full range. */
        public val SRGB_FULL: ColorMetadata =
            ColorMetadata("rgb", "bt709", "iec61966-2-1", "pc")

        /** Fully unspecified (must be resolved at ingest). */
        public val UNSPECIFIED: ColorMetadata =
            ColorMetadata("unknown", "unknown", "unknown", "unknown")
    }
}

/** Probe result for one source stream, as reported by the demuxer. */
public data class SourceProbe(
    public val codec: String,
    public val width: Int,
    public val height: Int,
    public val pixelFormat: PixelFormat,
    public val frameRate: FrameRate,
    public val constantFrameRate: Boolean,
    public val sampleAspectRatio: Rational = Rational.ONE,
    public val rotationDegrees: Int = 0,
    public val color: ColorMetadata = ColorMetadata.UNSPECIFIED,
    public val frameCount: Long = -1L,
    public val durationSeconds: Rational? = null,
    public val hasAudio: Boolean = false,
    public val audioSampleRate: Int = 0,
    public val audioChannels: Int = 0,
) {
    init {
        require(width > 0 && height > 0) { "dimensions must be positive" }
    }

    /** Display width after SAR and rotation are applied. */
    public val displayWidth: Int
        get() {
            val sarWidth = (width * sampleAspectRatio.toDouble()).roundToInt()
            return if (rotationDegrees % 180 != 0) height else sarWidth
        }

    /** Display height after SAR and rotation are applied. */
    public val displayHeight: Int
        get() {
            val sarWidth = (width * sampleAspectRatio.toDouble()).roundToInt()
            return if (rotationDegrees % 180 != 0) sarWidth else height
        }

    /** Display aspect ratio (width / height). */
    public val displayAspect: Double
        get() = displayWidth.toDouble() / displayHeight

    /** True when the source is already FFV1. */
    public val isFfv1: Boolean get() = codec.equals("ffv1", true)

    /** True for HDR sources (PQ or HLG transfer). */
    public val isHdr: Boolean get() = color.isPq || color.isHlg
}

/** One step of a normalization plan, in execution order. */
public sealed interface IngestStep {
    /** Human-readable, deterministic description of the step. */
    public fun describe(): String

    /** Bake rotation metadata into pixels. */
    public data class BakeRotation(
        public val degrees: Int,
    ) : IngestStep {
        override fun describe(): String = "bake-rotation($degrees)"
    }

    /** Resample anamorphic pixels to square (SAR -> 1:1). */
    public data class SquarePixels(
        public val fromSar: Rational,
        public val toWidth: Int,
        public val toHeight: Int,
    ) : IngestStep {
        override fun describe(): String = "square-pixels(sar=$fromSar, ${toWidth}x$toHeight)"
    }

    /** Convert VFR to CFR by drop/duplicate per the frame index plan. */
    public data class ToConstantRate(
        public val fromRate: FrameRate,
        public val toRate: FrameRate,
    ) : IngestStep {
        override fun describe(): String = "cfr($fromRate -> $toRate)"
    }

    /** Convert pixel format (bit depth / subsampling / alpha). */
    public data class ConvertPixelFormat(
        public val from: PixelFormat,
        public val to: PixelFormat,
    ) : IngestStep {
        override fun describe(): String = "pixfmt($from -> $to)"
    }

    /** Stamp explicit color metadata (no pixel change). */
    public data class TagColor(
        public val metadata: ColorMetadata,
    ) : IngestStep {
        override fun describe(): String =
            "tag-color(${metadata.matrix}/${metadata.primaries}/" +
                "${metadata.transfer}/${metadata.range})"
    }

    /** Convert color (matrix/range) with pixels actually transformed. */
    public data class ConvertColor(
        public val from: ColorMetadata,
        public val to: ColorMetadata,
    ) : IngestStep {
        override fun describe(): String =
            "convert-color(${from.matrix}/${from.range} -> " +
                "${to.matrix}/${to.range})"
    }

    /** Encode to the FFV1 mezzanine with fixed parameters. */
    public data class EncodeFfv1(
        public val version: Int,
        public val sliceCount: Int,
        public val gopSize: Int,
    ) : IngestStep {
        override fun describe(): String = "encode-ffv1(v$version, slices=$sliceCount, gop=$gopSize)"
    }

    /** Build and store the deterministic frame index. */
    public data object BuildFrameIndex : IngestStep {
        override fun describe(): String = "build-frame-index"
    }

    /** Extract audio to the normalized WAV sidecar. */
    public data class ExtractAudio(
        public val sampleRate: Int,
        public val channels: Int,
    ) : IngestStep {
        override fun describe(): String = "extract-audio(${sampleRate}Hz, ${channels}ch)"
    }

    /** Pad/crop dimensions to even (chroma subsampling requirement). */
    public data class EvenDimensions(
        public val toWidth: Int,
        public val toHeight: Int,
    ) : IngestStep {
        override fun describe(): String = "even-dimensions(${toWidth}x$toHeight)"
    }
}

/** The normalized asset contract every ingested clip must satisfy. */
public data class IngestContract(
    public val codec: String = "ffv1",
    public val ffv1Version: Int = 3,
    public val pixelFormat: PixelFormat = PixelFormat.YUV422P10,
    public val hdrPixelFormat: PixelFormat = PixelFormat.YUV422P10,
    public val maxFrameRate: FrameRate = FrameRate.FPS_60,
    public val gopSize: Int = 1,
    public val sliceCount: Int = 24,
    public val audioSampleRate: Int = 48000,
    public val audioChannels: Int = 2,
    public val requireSquarePixels: Boolean = true,
    public val requireExplicitColor: Boolean = true,
    public val maxWidth: Int = 7680,
    public val maxHeight: Int = 4320,
) {
    init {
        require(ffv1Version in 1..3) { "FFV1 version must be 1..3" }
        require(gopSize >= 1) { "gopSize must be >= 1" }
    }

    /** Pixel format required for a source (HDR keeps 10-bit minimum). */
    public fun requiredPixelFormat(source: SourceProbe): PixelFormat =
        if (source.isHdr || source.pixelFormat.bitDepth > 8) {
            hdrPixelFormat
        } else {
            pixelFormat
        }
}

/** A normalization plan: ordered steps plus the resulting asset shape. */
public data class IngestPlan(
    public val steps: List<IngestStep>,
    public val outputWidth: Int,
    public val outputHeight: Int,
    public val outputRate: FrameRate,
    public val outputPixelFormat: PixelFormat,
    public val outputColor: ColorMetadata,
    public val passthrough: Boolean,
) {
    /** Deterministic one-line summary of the plan. */
    public fun summary(): String =
        steps
            .joinToString(" -> ") { it.describe() }
            .ifEmpty { "passthrough" }

    /** Estimated mezzanine bytes for [frameCount] frames (raw upper bound). */
    public fun estimatedRawBytes(frameCount: Long): Long {
        val perFrame =
            outputWidth.toDouble() * outputHeight *
                outputPixelFormat.bytesPerPixel
        return (perFrame * frameCount).toLong()
    }
}

/** Normalized asset manifest stored next to the mezzanine. */
public data class IngestManifest(
    public val sourceCodec: String,
    public val width: Int,
    public val height: Int,
    public val frameRate: FrameRate,
    public val frameCount: Long,
    public val pixelFormat: PixelFormat,
    public val color: ColorMetadata,
    public val planSummary: String,
    public val fingerprint: String,
) {
    /** Duration in seconds (exact), from frame count and rate. */
    public val duration: Rational
        get() = frameRate.timeOfFrame(frameCount)

    /** Manifest as deterministic key=value lines (sorted keys). */
    public fun serialize(): String {
        val fields =
            sortedMapOf(
                "codec" to "ffv1",
                "color.matrix" to color.matrix,
                "color.primaries" to color.primaries,
                "color.range" to color.range,
                "color.transfer" to color.transfer,
                "fingerprint" to fingerprint,
                "frameCount" to frameCount.toString(),
                "frameRate" to frameRate.toString(),
                "height" to height.toString(),
                "pixelFormat" to pixelFormat.name,
                "plan" to planSummary,
                "sourceCodec" to sourceCodec,
                "width" to width.toString(),
            )
        return fields.entries.joinToString("\n") { "${it.key}=${it.value}" }
    }

    public companion object {
        /** Parses [serialize] output back into a manifest. */
        public fun parse(text: String): IngestManifest {
            val fields = HashMap<String, String>()
            for (line in text.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq > 0) {
                    fields[line.substring(0, eq)] =
                        line.substring(eq + 1)
                }
            }

            fun required(key: String): String = fields[key] ?: throw IllegalArgumentException("missing $key")
            val rateParts = required("frameRate").split('/')
            return IngestManifest(
                sourceCodec = required("sourceCodec"),
                width = required("width").toInt(),
                height = required("height").toInt(),
                frameRate =
                    FrameRate(
                        rateParts[0].toLong(),
                        rateParts[1].toLong(),
                    ),
                frameCount = required("frameCount").toLong(),
                pixelFormat = PixelFormat.valueOf(required("pixelFormat")),
                color =
                    ColorMetadata(
                        matrix = required("color.matrix"),
                        primaries = required("color.primaries"),
                        transfer = required("color.transfer"),
                        range = required("color.range"),
                    ),
                planSummary = required("plan"),
                fingerprint = required("fingerprint"),
            )
        }
    }
}

/** Contract validation and plan construction. Stateless. */
public object Ingest {
    /**
     * Guesses color metadata for unspecified sources by resolution and
     * transfer hints, following common practice: >= 4K or PQ/HLG hints
     * imply BT.2020, HD implies BT.709, SD implies BT.601.
     */
    public fun inferColor(source: SourceProbe): ColorMetadata {
        if (!source.color.isUnspecified) return source.color
        return when {
            source.color.isPq -> ColorMetadata.BT2020_PQ
            source.color.isHlg -> ColorMetadata.BT2020_HLG
            source.displayWidth >= 3840 || source.displayHeight >= 2160 ->
                ColorMetadata("bt2020nc", "bt2020", "bt2020-10", "tv")
            source.displayHeight > 576 -> ColorMetadata.BT709_LIMITED
            else -> ColorMetadata("smpte170m", "smpte170m", "bt709", "tv")
        }
    }

    /** Problems that make [source] unacceptable even after normalization. */
    public fun rejectReasons(
        source: SourceProbe,
        contract: IngestContract = IngestContract(),
    ): List<String> {
        val problems = ArrayList<String>()
        if (source.displayWidth > contract.maxWidth ||
            source.displayHeight > contract.maxHeight
        ) {
            problems += "dimensions ${source.displayWidth}x" +
                "${source.displayHeight} exceed contract maximum " +
                "${contract.maxWidth}x${contract.maxHeight}"
        }
        if (source.frameRate.fps > contract.maxFrameRate.fps + 0.01) {
            problems += "frame rate ${source.frameRate} exceeds contract " +
                "maximum ${contract.maxFrameRate}"
        }
        if (source.rotationDegrees % 90 != 0) {
            problems += "rotation ${source.rotationDegrees} is not a " +
                "multiple of 90 degrees"
        }
        if (source.frameCount == 0L) problems += "source has no frames"
        return problems
    }

    /** True when [source] already satisfies the contract as-is. */
    public fun satisfiesContract(
        source: SourceProbe,
        contract: IngestContract = IngestContract(),
    ): Boolean =
        source.isFfv1 &&
            source.pixelFormat == contract.requiredPixelFormat(source) &&
            source.constantFrameRate &&
            source.sampleAspectRatio == Rational.ONE &&
            source.rotationDegrees % 360 == 0 &&
            !source.color.isUnspecified &&
            source.width % 2 == 0 &&
            source.height % 2 == 0 &&
            rejectReasons(source, contract).isEmpty()

    /**
     * Builds the normalization plan for [source]. Steps are ordered so
     * geometry is fixed before rate conversion and encoding; a source
     * that already satisfies the contract yields a passthrough plan.
     */
    public fun plan(
        source: SourceProbe,
        contract: IngestContract = IngestContract(),
    ): IngestPlan {
        val rejections = rejectReasons(source, contract)
        require(rejections.isEmpty()) {
            "source rejected: ${rejections.joinToString("; ")}"
        }
        val steps = ArrayList<IngestStep>()
        var width = source.width
        var height = source.height

        if (source.rotationDegrees % 360 != 0) {
            steps +=
                IngestStep.BakeRotation(
                    ((source.rotationDegrees % 360) + 360) % 360,
                )
            if (source.rotationDegrees % 180 != 0) {
                val tmp = width
                width = height
                height = tmp
            }
        }
        if (contract.requireSquarePixels &&
            source.sampleAspectRatio != Rational.ONE
        ) {
            val squaredWidth =
                (width * source.sampleAspectRatio.toDouble())
                    .roundToInt()
                    .coerceAtLeast(2)
            steps +=
                IngestStep.SquarePixels(
                    source.sampleAspectRatio,
                    squaredWidth,
                    height,
                )
            width = squaredWidth
        }
        val targetFormat = contract.requiredPixelFormat(source)
        if (targetFormat.chromaSubsampling != "4:4:4" &&
            targetFormat.chromaSubsampling != "mono"
        ) {
            val evenWidth = if (width % 2 == 0) width else width + 1
            val evenHeight = if (height % 2 == 0) height else height + 1
            if (evenWidth != width || evenHeight != height) {
                steps += IngestStep.EvenDimensions(evenWidth, evenHeight)
                width = evenWidth
                height = evenHeight
            }
        }
        val outputColor = inferColor(source)
        if (source.color.isUnspecified && contract.requireExplicitColor) {
            steps += IngestStep.TagColor(outputColor)
        }
        if (!source.constantFrameRate) {
            steps +=
                IngestStep.ToConstantRate(
                    source.frameRate,
                    source.frameRate,
                )
        }
        if (source.pixelFormat != targetFormat) {
            steps +=
                IngestStep.ConvertPixelFormat(
                    source.pixelFormat,
                    targetFormat,
                )
        }
        val passthrough = satisfiesContract(source, contract)
        if (!passthrough) {
            steps +=
                IngestStep.EncodeFfv1(
                    version = contract.ffv1Version,
                    sliceCount = sliceCountFor(width, height, contract),
                    gopSize = contract.gopSize,
                )
            steps += IngestStep.BuildFrameIndex
        }
        if (source.hasAudio &&
            (
                source.audioSampleRate != contract.audioSampleRate ||
                    source.audioChannels != contract.audioChannels
            )
        ) {
            steps +=
                IngestStep.ExtractAudio(
                    contract.audioSampleRate,
                    contract.audioChannels,
                )
        }
        return IngestPlan(
            steps = steps,
            outputWidth = width,
            outputHeight = height,
            outputRate = source.frameRate,
            outputPixelFormat = targetFormat,
            outputColor = outputColor,
            passthrough = passthrough,
        )
    }

    /** FFV1 slice count scaled by resolution, capped by the contract. */
    public fun sliceCountFor(
        width: Int,
        height: Int,
        contract: IngestContract = IngestContract(),
    ): Int {
        val megapixels = width.toDouble() * height / 1_000_000.0
        val suggested =
            when {
                megapixels >= 8.0 -> 32
                megapixels >= 2.0 -> 24
                megapixels >= 0.5 -> 12
                else -> 4
            }
        return minOf(suggested, max(1, contract.sliceCount))
    }

    /**
     * Deterministic fingerprint (FNV-1a 64) over the contract-relevant
     * fields. Same source shape + same plan = same fingerprint, always.
     */
    public fun fingerprint(
        source: SourceProbe,
        plan: IngestPlan,
        frameCount: Long,
    ): String {
        val material =
            listOf(
                source.codec.lowercase(),
                plan.outputWidth.toString(),
                plan.outputHeight.toString(),
                plan.outputRate.toString(),
                frameCount.toString(),
                plan.outputPixelFormat.name,
                plan.outputColor.matrix,
                plan.outputColor.primaries,
                plan.outputColor.transfer,
                plan.outputColor.range,
                plan.summary(),
            ).joinToString("|")
        var hash = -3750763034362895579L // FNV offset basis
        for (byte in material.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L // FNV prime
        }
        return "ffv1-" +
            java.lang.Long
                .toUnsignedString(hash, 16)
                .padStart(16, '0')
    }

    /** Builds the manifest for a completed ingest. */
    public fun manifest(
        source: SourceProbe,
        plan: IngestPlan,
        frameCount: Long,
    ): IngestManifest =
        IngestManifest(
            sourceCodec = source.codec,
            width = plan.outputWidth,
            height = plan.outputHeight,
            frameRate = plan.outputRate,
            frameCount = frameCount,
            pixelFormat = plan.outputPixelFormat,
            color = plan.outputColor,
            planSummary = plan.summary(),
            fingerprint = fingerprint(source, plan, frameCount),
        )

    /**
     * Expected output frame count after CFR normalization: duration x
     * rate, rounded. Uses probe frame count when already CFR.
     */
    public fun expectedOutputFrames(source: SourceProbe): Long {
        if (source.constantFrameRate && source.frameCount > 0) {
            return source.frameCount
        }
        val duration = source.durationSeconds ?: return source.frameCount
        val frames =
            duration *
                Rational(
                    source.frameRate.numerator,
                    source.frameRate.denominator,
                )
        return Math.round(frames.toDouble()).coerceAtLeast(0)
    }

    /** True when two probes describe the same normalized asset shape. */
    public fun sameShape(
        a: SourceProbe,
        b: SourceProbe,
    ): Boolean =
        a.displayWidth == b.displayWidth &&
            a.displayHeight == b.displayHeight &&
            abs(a.frameRate.fps - b.frameRate.fps) < 0.001 &&
            a.pixelFormat == b.pixelFormat
}
