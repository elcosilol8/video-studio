package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Colour QA and container/metadata QA (number 97).
 *
 * Colour: sRGB <-> linear <-> XYZ <-> Lab conversions, CIEDE2000 delta-E,
 * palette compliance (every sampled colour near an approved token), and
 * hue-rotation checks for brand drift. Metadata: the deliverable spec a
 * Reel must satisfy (resolution, fps, codecs, bitrate, GOP, A/V sync)
 * expressed as data so platform changes are a spec edit, not code surgery.
 */

public data class LabColor(
    val l: Double,
    val a: Double,
    val b: Double,
)

public data class HslColor(
    val hueDegrees: Double,
    val saturation: Double,
    val lightness: Double,
)

public object ColorQa {
    public fun srgbToLinear(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    public fun linearToSrgb(value: Double): Int {
        val c = value.coerceIn(0.0, 1.0)
        val encoded = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055
        return (encoded * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    /** sRGB (D65) to CIE Lab. */
    public fun toLab(argb: Int): LabColor {
        val r = srgbToLinear(ArgbFrame.redOf(argb))
        val g = srgbToLinear(ArgbFrame.greenOf(argb))
        val b = srgbToLinear(ArgbFrame.blueOf(argb))
        // Linear sRGB -> XYZ (D65).
        var x = r * 0.4124564 + g * 0.3575761 + b * 0.1804375
        var y = r * 0.2126729 + g * 0.7151522 + b * 0.0721750
        var z = r * 0.0193339 + g * 0.1191920 + b * 0.9503041
        x /= 0.95047
        z /= 1.08883

        fun f(t: Double): Double = if (t > 0.008856) t.pow(1.0 / 3.0) else 7.787 * t + 16.0 / 116.0
        val fx = f(x)
        val fy = f(y)
        val fz = f(z)
        return LabColor(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    /** CIEDE2000 colour difference. ~1 = just noticeable, >5 = clearly different. */
    public fun deltaE2000(
        first: LabColor,
        second: LabColor,
    ): Double {
        val avgL = (first.l + second.l) / 2.0
        val c1 = sqrt(first.a * first.a + first.b * first.b)
        val c2 = sqrt(second.a * second.a + second.b * second.b)
        val avgC = (c1 + c2) / 2.0
        val avgC7 = avgC.pow(7)
        val g = 0.5 * (1.0 - sqrt(avgC7 / (avgC7 + 25.0.pow(7))))
        val a1p = first.a * (1.0 + g)
        val a2p = second.a * (1.0 + g)
        val c1p = sqrt(a1p * a1p + first.b * first.b)
        val c2p = sqrt(a2p * a2p + second.b * second.b)
        val avgCp = (c1p + c2p) / 2.0

        fun hue(
            ap: Double,
            b: Double,
        ): Double {
            if (ap == 0.0 && b == 0.0) return 0.0
            val degrees = Math.toDegrees(atan2(b, ap))
            return if (degrees < 0) degrees + 360.0 else degrees
        }
        val h1p = hue(a1p, first.b)
        val h2p = hue(a2p, second.b)
        val avgHp =
            when {
                c1p == 0.0 || c2p == 0.0 -> h1p + h2p
                abs(h1p - h2p) <= 180.0 -> (h1p + h2p) / 2.0
                h1p + h2p < 360.0 -> (h1p + h2p + 360.0) / 2.0
                else -> (h1p + h2p - 360.0) / 2.0
            }
        val t =
            1.0 - 0.17 * cos(Math.toRadians(avgHp - 30.0)) +
                0.24 * cos(Math.toRadians(2.0 * avgHp)) +
                0.32 * cos(Math.toRadians(3.0 * avgHp + 6.0)) -
                0.20 * cos(Math.toRadians(4.0 * avgHp - 63.0))
        val deltaHp =
            when {
                c1p == 0.0 || c2p == 0.0 -> 0.0
                abs(h2p - h1p) <= 180.0 -> h2p - h1p
                h2p - h1p > 180.0 -> h2p - h1p - 360.0
                else -> h2p - h1p + 360.0
            }
        val deltaLp = second.l - first.l
        val deltaCp = c2p - c1p
        val deltaHpTerm = 2.0 * sqrt(c1p * c2p) * sin(Math.toRadians(deltaHp / 2.0))
        val sl = 1.0 + 0.015 * (avgL - 50.0).pow(2) / sqrt(20.0 + (avgL - 50.0).pow(2))
        val sc = 1.0 + 0.045 * avgCp
        val sh = 1.0 + 0.015 * avgCp * t
        val avgCp7 = avgCp.pow(7)
        val rc = 2.0 * sqrt(avgCp7 / (avgCp7 + 25.0.pow(7)))
        val deltaTheta = 30.0 * expNegSquare((avgHp - 275.0) / 25.0)
        val rt = -sin(Math.toRadians(2.0 * deltaTheta)) * rc
        val termL = deltaLp / sl
        val termC = deltaCp / sc
        val termH = deltaHpTerm / sh
        return sqrt(termL * termL + termC * termC + termH * termH + rt * termC * termH)
    }

    private fun expNegSquare(x: Double): Double = kotlin.math.exp(-x * x)

    public fun deltaE(
        argbA: Int,
        argbB: Int,
    ): Double = deltaE2000(toLab(argbA), toLab(argbB))

    public fun toHsl(argb: Int): HslColor {
        val r = ArgbFrame.redOf(argb) / 255.0
        val g = ArgbFrame.greenOf(argb) / 255.0
        val b = ArgbFrame.blueOf(argb) / 255.0
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val lightness = (max + min) / 2.0
        val delta = max - min
        if (delta == 0.0) return HslColor(0.0, 0.0, lightness)
        val saturation = if (lightness > 0.5) delta / (2.0 - max - min) else delta / (max + min)
        val hue =
            when (max) {
                r -> 60.0 * (((g - b) / delta) % 6.0)
                g -> 60.0 * ((b - r) / delta + 2.0)
                else -> 60.0 * ((r - g) / delta + 4.0)
            }
        return HslColor(if (hue < 0) hue + 360.0 else hue, saturation, lightness)
    }

    /** Smallest angular distance between two hues, 0..180. */
    public fun hueDistance(
        a: Double,
        b: Double,
    ): Double {
        val diff = abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    public fun parseHexColor(raw: String): Int? {
        val trimmed = raw.trim().removePrefix("#")
        return when (trimmed.length) {
            6 -> trimmed.toIntOrNull(16)?.let { it or (0xFF shl 24) }
            8 -> trimmed.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    public fun toHexColor(argb: Int): String =
        "#%02X%02X%02X".format(ArgbFrame.redOf(argb), ArgbFrame.greenOf(argb), ArgbFrame.blueOf(argb))

    /**
     * Palette compliance: samples the frame on a grid, finds each sample's
     * nearest approved palette colour in delta-E, and reports the fraction
     * of samples beyond [maxDeltaE]. Anti-aliased edges land between tokens,
     * hence a fraction budget rather than a hard per-pixel rule.
     */
    public fun paletteCompliance(
        frame: ArgbFrame,
        palette: List<Int>,
        maxDeltaE: Double = 12.0,
        maxOutlierFraction: Double = 0.05,
        sampleStep: Int = 4,
    ): CheckResult {
        require(palette.isNotEmpty()) { "palette must not be empty" }
        require(sampleStep >= 1) { "sampleStep must be >= 1" }
        val paletteLab = palette.map { toLab(it) }
        var samples = 0L
        var outliers = 0L
        var worstDelta = 0.0
        var deltaSum = 0.0
        var y = 0
        while (y < frame.height) {
            var x = 0
            while (x < frame.width) {
                val lab = toLab(frame[x, y])
                var nearest = Double.MAX_VALUE
                for (candidate in paletteLab) {
                    val d = deltaE2000(lab, candidate)
                    if (d < nearest) nearest = d
                }
                samples++
                deltaSum += nearest
                if (nearest > worstDelta) worstDelta = nearest
                if (nearest > maxDeltaE) outliers++
                x += sampleStep
            }
            y += sampleStep
        }
        val outlierFraction = if (samples == 0L) 0.0 else outliers.toDouble() / samples
        val measurements =
            listOf(
                Measurement("paletteOutlierFraction", outlierFraction, "", "<= $maxOutlierFraction", outlierFraction <= maxOutlierFraction),
                Measurement("meanNearestDeltaE", if (samples == 0L) 0.0 else deltaSum / samples),
                Measurement("worstNearestDeltaE", worstDelta),
            )
        return if (outlierFraction <= maxOutlierFraction) {
            CheckResult.pass("palette-compliance", "palette compliance", measurements)
        } else {
            CheckResult.fail(
                "palette-compliance",
                "palette compliance",
                "${QaMath.formatFixed(outlierFraction * 100, 1)}% of samples are >$maxDeltaE delta-E " +
                    "from every palette colour",
                Severity.MEDIUM,
                measurements,
            )
        }
    }

    /** Dominant colours by quantised bucket (4 bits/channel), most frequent first. */
    public fun dominantColors(
        frame: ArgbFrame,
        topN: Int = 6,
        sampleStep: Int = 2,
    ): List<Pair<Int, Double>> {
        require(topN > 0 && sampleStep >= 1) { "bad arguments" }
        val buckets = HashMap<Int, Long>()
        val representatives = HashMap<Int, Int>()
        var total = 0L
        var y = 0
        while (y < frame.height) {
            var x = 0
            while (x < frame.width) {
                val p = frame[x, y]
                val key =
                    ((ArgbFrame.redOf(p) shr 4) shl 8) or
                        ((ArgbFrame.greenOf(p) shr 4) shl 4) or (ArgbFrame.blueOf(p) shr 4)
                buckets[key] = (buckets[key] ?: 0L) + 1L
                representatives.putIfAbsent(key, p)
                total++
                x += sampleStep
            }
            y += sampleStep
        }
        return buckets.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Long>> { it.value }.thenBy { it.key })
            .take(topN)
            .map { representatives.getValue(it.key) to (it.value.toDouble() / total) }
    }

    /** Mean saturation; near-zero on a colour piece means a greyscale accident. */
    public fun meanSaturation(
        frame: ArgbFrame,
        sampleStep: Int = 4,
    ): Double {
        var acc = 0.0
        var n = 0L
        var y = 0
        while (y < frame.height) {
            var x = 0
            while (x < frame.width) {
                acc += toHsl(frame[x, y]).saturation
                n++
                x += sampleStep
            }
            y += sampleStep
        }
        return if (n == 0L) 0.0 else acc / n
    }
}

/** Deliverable media facts, as probed from a container (ffprobe-shaped). */
public data class MediaInfo(
    val container: String,
    val width: Int,
    val height: Int,
    val fpsNumerator: Int,
    val fpsDenominator: Int,
    val durationMs: Long,
    val videoCodec: String,
    val audioCodec: String?,
    val videoBitrateKbps: Double,
    val audioBitrateKbps: Double?,
    val audioSampleRateHz: Int?,
    val audioChannels: Int?,
    val keyframeIntervalFrames: Int?,
    val fileSizeBytes: Long,
    val audioStartOffsetMs: Long = 0L,
    val colorSpace: String = "bt709",
    val rotationDegrees: Int = 0,
) {
    public val fps: Double get() = if (fpsDenominator == 0) 0.0 else fpsNumerator.toDouble() / fpsDenominator
    public val aspectRatio: Double get() = if (height == 0) 0.0 else width.toDouble() / height
    public val isVertical: Boolean get() = height > width
}

/** What a deliverable must look like; platform presets below. */
public data class MediaSpec(
    val name: String,
    val expectedWidth: Int,
    val expectedHeight: Int,
    val fpsRange: DoubleRange,
    val durationRangeMs: LongRange,
    val allowedVideoCodecs: Set<String>,
    val allowedAudioCodecs: Set<String>,
    val maxFileSizeBytes: Long,
    val minVideoBitrateKbps: Double,
    val maxKeyframeIntervalFrames: Int,
    val maxAudioStartOffsetMs: Long = 100L,
    val requireAudio: Boolean = true,
) {
    public companion object {
        public val REEL_1080x1920: MediaSpec =
            MediaSpec(
                name = "reel-1080x1920",
                expectedWidth = 1080,
                expectedHeight = 1920,
                fpsRange = DoubleRange(24.0, 60.0),
                durationRangeMs = 3_000L..180_000L,
                allowedVideoCodecs = setOf("h264", "hevc"),
                allowedAudioCodecs = setOf("aac"),
                maxFileSizeBytes = 250L * 1024 * 1024,
                minVideoBitrateKbps = 4_000.0,
                maxKeyframeIntervalFrames = 60,
            )

        public val SHORTS_1080x1920: MediaSpec =
            REEL_1080x1920.copy(
                name = "shorts-1080x1920",
                durationRangeMs = 3_000L..180_000L,
                allowedVideoCodecs = setOf("h264", "vp9", "av1"),
                allowedAudioCodecs = setOf("aac", "opus"),
            )

        public val SQUARE_1080: MediaSpec =
            REEL_1080x1920.copy(
                name = "square-1080",
                expectedWidth = 1080,
                expectedHeight = 1080,
            )
    }
}

public object MediaQa {
    public fun validate(
        info: MediaInfo,
        spec: MediaSpec,
    ): CheckResult {
        val problems = mutableListOf<String>()
        if (info.width != spec.expectedWidth || info.height != spec.expectedHeight) {
            problems += "size ${info.width}x${info.height} != ${spec.expectedWidth}x${spec.expectedHeight}"
        }
        if (info.width % 2 != 0 || info.height % 2 != 0) {
            problems += "odd dimensions break 4:2:0 chroma subsampling"
        }
        if (info.fps !in spec.fpsRange) {
            problems += "fps ${QaMath.formatFixed(info.fps, 3)} outside ${spec.fpsRange}"
        }
        if (info.durationMs !in spec.durationRangeMs) {
            problems += "duration ${info.durationMs}ms outside ${spec.durationRangeMs}"
        }
        if (info.videoCodec.lowercase() !in spec.allowedVideoCodecs) {
            problems += "video codec '${info.videoCodec}' not in ${spec.allowedVideoCodecs}"
        }
        if (spec.requireAudio && info.audioCodec == null) {
            problems += "missing audio stream"
        }
        info.audioCodec?.let {
            if (it.lowercase() !in spec.allowedAudioCodecs) {
                problems += "audio codec '$it' not in ${spec.allowedAudioCodecs}"
            }
        }
        if (info.fileSizeBytes > spec.maxFileSizeBytes) {
            problems += "file size ${info.fileSizeBytes} > ${spec.maxFileSizeBytes}"
        }
        if (info.videoBitrateKbps < spec.minVideoBitrateKbps) {
            problems += "video bitrate ${QaMath.formatFixed(info.videoBitrateKbps, 0)}kbps < " +
                "${spec.minVideoBitrateKbps}kbps (platform will crush it further)"
        }
        info.keyframeIntervalFrames?.let {
            if (it > spec.maxKeyframeIntervalFrames) {
                problems += "keyframe interval $it > ${spec.maxKeyframeIntervalFrames} (seek/loop pain)"
            }
        }
        if (abs(info.audioStartOffsetMs) > spec.maxAudioStartOffsetMs) {
            problems += "audio starts ${info.audioStartOffsetMs}ms off video (lip-sync)"
        }
        if (info.rotationDegrees % 360 != 0) {
            problems += "rotation metadata ${info.rotationDegrees}° set; bake it into pixels"
        }
        val measurements =
            listOf(
                Measurement("width", info.width.toDouble(), "px"),
                Measurement("height", info.height.toDouble(), "px"),
                Measurement("fps", info.fps),
                Measurement("durationMs", info.durationMs.toDouble(), "ms"),
                Measurement("videoBitrateKbps", info.videoBitrateKbps, "kbps"),
                Measurement("fileSizeBytes", info.fileSizeBytes.toDouble(), "B"),
            )
        return if (problems.isEmpty()) {
            CheckResult.pass("media-spec:${spec.name}", "media spec ${spec.name}", measurements)
        } else {
            CheckResult.fail(
                "media-spec:${spec.name}",
                "media spec ${spec.name}",
                problems.joinToString("; "),
                Severity.HIGH,
                measurements,
            )
        }
    }

    /**
     * A/V sync drift over a long render: compares audio and video durations
     * and the implied drift at the end; >40ms is perceptible on speech.
     */
    public fun avSyncDrift(
        videoDurationMs: Long,
        audioDurationMs: Long,
        maxDriftMs: Long = 40L,
    ): CheckResult {
        val drift = audioDurationMs - videoDurationMs
        val measurement =
            Measurement(
                "avDriftMs",
                drift.toDouble(),
                "ms",
                "|drift| <= $maxDriftMs",
                abs(drift) <= maxDriftMs,
            )
        return if (abs(drift) <= maxDriftMs) {
            CheckResult.pass("av-sync", "A/V sync drift", listOf(measurement))
        } else {
            CheckResult.fail(
                "av-sync",
                "A/V sync drift",
                "audio is ${if (drift > 0) "longer" else "shorter"} than video by ${abs(drift)}ms",
                Severity.HIGH,
                listOf(measurement),
            )
        }
    }

    /** Frame-count/duration consistency: catches fps metadata lies. */
    public fun frameCountConsistency(
        frameCount: Long,
        fps: Double,
        durationMs: Long,
        toleranceFrames: Long = 2L,
    ): CheckResult {
        require(fps > 0) { "fps must be positive" }
        val expectedFrames = (durationMs * fps / 1000.0).toLong()
        val delta = abs(frameCount - expectedFrames)
        val measurement =
            Measurement(
                "frameCountDelta",
                delta.toDouble(),
                "frames",
                "<= $toleranceFrames",
                delta <= toleranceFrames,
            )
        return if (delta <= toleranceFrames) {
            CheckResult.pass("frame-count", "frame count consistency", listOf(measurement))
        } else {
            CheckResult.fail(
                "frame-count",
                "frame count consistency",
                "$frameCount frames at ${QaMath.formatFixed(fps, 3)}fps should span " +
                    "${frameCount * 1000 / fps}ms, container says ${durationMs}ms",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }
}
