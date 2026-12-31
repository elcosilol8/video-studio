package com.rotalex.videostudio.core.engine.color

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Tone mapping and gamut mapping (number 71, color/HDR/LUT).
 *
 * Operators work on linear RGB (scene-referred, 1.0 = SDR reference
 * white unless stated) and return display-linear RGB. BT.2390 Hermite
 * spline is the broadcast HDR->SDR default; Reinhard extended, ACES
 * fitted (Narkowicz) and Hable cover filmic looks. Gamut mapping is a
 * soft clip towards the gamut boundary along constant-hue lines in
 * linear RGB (desaturate towards luma), which avoids hue twists.
 */

/** A tone mapping operator on linear RGB. */
public interface ToneMapper {
    /** Display name. */
    public val name: String

    /** Maps linear RGB to display-linear RGB. */
    public fun map(linear: Vec3): Vec3

    /** Maps a single luminance value (curve only). */
    public fun mapLuminance(y: Double): Double = map(Vec3(y, y, y)).y
}

/** No tone mapping (clamp only at output). */
public object NoToneMap : ToneMapper {
    override val name: String = "none"

    override fun map(linear: Vec3): Vec3 = linear
}

/**
 * Reinhard extended: y = x(1 + x/L^2)/(1 + x), with white point [white]
 * mapped to 1.0. Applied per channel or on luma with ratio preservation.
 */
public class ReinhardToneMap(
    public val white: Double = 4.0,
    public val perChannel: Boolean = false,
    public val space: RgbColorSpace = RgbColorSpace.REC709,
) : ToneMapper {
    init {
        require(white > 0.0) { "white must be positive" }
    }

    override val name: String = "Reinhard (white=$white)"

    /** The Reinhard curve for one value. */
    public fun curve(x: Double): Double {
        if (x <= 0.0) return x
        return x * (1.0 + x / (white * white)) / (1.0 + x)
    }

    override fun map(linear: Vec3): Vec3 {
        if (perChannel) {
            return Vec3(curve(linear.x), curve(linear.y), curve(linear.z))
        }
        val y = YCbCr.luma(linear, space)
        if (y <= 0.0) return linear
        return linear * (curve(y) / y)
    }

    override fun mapLuminance(y: Double): Double = curve(y)
}

/** ACES fitted approximation (Krzysztof Narkowicz), per channel. */
public object AcesToneMap : ToneMapper {
    override val name: String = "ACES fitted"

    /** ACES curve for one value. */
    public fun curve(x: Double): Double {
        val v = max(x, 0.0)
        return (
            (v * (2.51 * v + 0.03)) /
                (v * (2.43 * v + 0.59) + 0.14)
        ).coerceIn(0.0, 1.0)
    }

    override fun map(linear: Vec3): Vec3 =
        Vec3(
            curve(linear.x),
            curve(linear.y),
            curve(linear.z),
        )

    override fun mapLuminance(y: Double): Double = curve(y)
}

/** Hable (Uncharted 2) filmic curve with exposure bias. */
public class HableToneMap(
    public val exposureBias: Double = 2.0,
    public val white: Double = 11.2,
) : ToneMapper {
    override val name: String = "Hable"

    private fun partial(x: Double): Double {
        val a = 0.15
        val b = 0.50
        val c = 0.10
        val d = 0.20
        val e = 0.02
        val f = 0.30
        return (
            (x * (a * x + c * b) + d * e) /
                (x * (a * x + b) + d * f)
        ) - e / f
    }

    /** Hable curve for one value, white-normalized. */
    public fun curve(x: Double): Double {
        if (x <= 0.0) return 0.0
        return partial(x * exposureBias) / partial(white)
    }

    override fun map(linear: Vec3): Vec3 =
        Vec3(
            curve(linear.x),
            curve(linear.y),
            curve(linear.z),
        )

    override fun mapLuminance(y: Double): Double = curve(y)
}

/**
 * BT.2390 Hermite-spline tone mapping for HDR (PQ) to SDR.
 * Inputs/outputs are PQ-normalized luminance (1.0 = 10,000 nits) in the
 * curve domain; [map] expects linear RGB where 1.0 = 10,000 nits and
 * returns linear RGB where 1.0 = [targetPeakNits].
 */
public class Bt2390ToneMap(
    public val sourcePeakNits: Double = 1000.0,
    public val targetPeakNits: Double = 100.0,
    public val space: RgbColorSpace = RgbColorSpace.REC2020,
) : ToneMapper {
    init {
        require(sourcePeakNits > 0 && targetPeakNits > 0) {
            "peak luminances must be positive"
        }
    }

    override val name: String =
        "BT.2390 ($sourcePeakNits -> $targetPeakNits nits)"

    // PQ-normalized source/target peaks and knee point (BT.2390-4 §5.4).
    private val pqSource: Double = PqTransfer.encodeNits(sourcePeakNits)
    private val pqTarget: Double = PqTransfer.encodeNits(targetPeakNits)
    private val knee: Double =
        run {
            val maxLum = pqSource
            val target = pqTarget
            // KS = 1.5*target - 0.5*maxLum, clamped into [0, target]... the
            // report defines KS from normalized values; keep it in range.
            (1.5 * target - 0.5 * maxLum).coerceIn(0.0, target)
        }

    /**
     * BT.2390 curve in PQ domain: input PQ signal 0..1, output PQ
     * signal scaled so source peak lands on target peak.
     */
    public fun curvePq(pqSignal: Double): Double {
        val e = pqSignal.coerceIn(0.0, 1.0)
        if (e <= knee) {
            // Below the knee: linear scale towards target.
            return if (knee <= 0.0) {
                e * pqTarget / max(pqSource, 1e-9)
            } else {
                e // identity in PQ below knee per BT.2390 when KS<=target
            }
        }
        val t = (e - knee) / (pqSource - knee).coerceAtLeast(1e-9)
        val tc = t.coerceIn(0.0, 1.0)
        // Hermite spline from (KS, KS) to (maxLum, target) with slopes
        // 1 at the knee and 0 at the peak.
        val t2 = tc * tc
        val t3 = t2 * tc
        val h00 = 2 * t3 - 3 * t2 + 1
        val h10 = t3 - 2 * t2 + tc
        val h01 = -2 * t3 + 3 * t2
        val span = pqSource - knee
        return h00 * knee + h10 * span * 1.0 + h01 * pqTarget
    }

    override fun mapLuminance(y: Double): Double {
        // y: linear, 1.0 = 10,000 nits. Convert via PQ domain.
        val nits = y * PqTransfer.MAX_NITS
        val pqIn = PqTransfer.encodeNits(max(nits, 0.0))
        val pqOut = curvePq(pqIn)
        val outNits = PqTransfer.decodeToNits(pqOut)
        return outNits / targetPeakNits
    }

    override fun map(linear: Vec3): Vec3 {
        val y = YCbCr.luma(linear, space)
        if (y <= 0.0) return linear
        val mapped = mapLuminance(y)
        // Ratio preservation in linear, then soft gamut clip.
        val scaled = linear * (mapped / y)
        return GamutMapping.softClip(scaled)
    }
}

/** Exponential (filmic) tone map: 1 - exp(-exposure * x). */
public class ExponentialToneMap(
    public val exposure: Double = 1.0,
) : ToneMapper {
    override val name: String = "exponential"

    /** Curve for one value. */
    public fun curve(x: Double): Double = if (x <= 0.0) x else 1.0 - exp(-exposure * x)

    override fun map(linear: Vec3): Vec3 =
        Vec3(
            curve(linear.x),
            curve(linear.y),
            curve(linear.z),
        )

    override fun mapLuminance(y: Double): Double = curve(y)
}

/** AgX approximation (per-channel sigmoid in log space, simplified). */
public object AgxToneMap : ToneMapper {
    override val name: String = "AgX (approx)"

    private const val MIN_EV = -12.47393
    private const val MAX_EV = 4.026069

    /** AgX curve for one value. */
    public fun curve(x: Double): Double {
        if (x <= 0.0) return 0.0
        val log2 = ln(x) / ln(2.0)
        val t = ((log2 - MIN_EV) / (MAX_EV - MIN_EV)).coerceIn(0.0, 1.0)
        // Polynomial sigmoid fit used by common AgX approximations.
        val t2 = t * t
        val t3 = t2 * t
        val t4 = t3 * t
        val t5 = t4 * t
        val t6 = t5 * t
        return (
            15.5 * t6 - 40.14 * t5 + 31.96 * t4 - 6.868 * t3 +
                0.4298 * t2 + 0.1191 * t - 0.00232
        ).coerceIn(0.0, 1.0)
    }

    override fun map(linear: Vec3): Vec3 =
        Vec3(
            curve(linear.x),
            curve(linear.y),
            curve(linear.z),
        )

    override fun mapLuminance(y: Double): Double = curve(y)
}

/** Gamut mapping into the unit cube without hue twists. */
public object GamutMapping {
    /**
     * Soft clip: values above 1 compress smoothly; negative values
     * compress towards 0. Per channel, C1-continuous at the knee.
     */
    public fun softClip(
        linear: Vec3,
        knee: Double = 0.8,
    ): Vec3 =
        Vec3(
            softClipChannel(linear.x, knee),
            softClipChannel(linear.y, knee),
            softClipChannel(linear.z, knee),
        )

    /** Soft clip for one channel. */
    public fun softClipChannel(
        x: Double,
        knee: Double = 0.8,
    ): Double {
        require(knee in 0.0..1.0) { "knee must be in 0..1" }
        return when {
            x < 0.0 -> {
                val t = -x / (1.0 - knee).coerceAtLeast(1e-9)
                -((1.0 - knee) * t / (1.0 + t))
            }
            x <= knee -> x
            else -> {
                val t = (x - knee) / (1.0 - knee).coerceAtLeast(1e-9)
                knee + (1.0 - knee) * t / (1.0 + t)
            }
        }
    }

    /**
     * Desaturates towards luma until in gamut (constant luma, hue
     * preserved in the RGB-ratio sense). Binary search on saturation.
     */
    public fun desaturateToGamut(
        linear: Vec3,
        space: RgbColorSpace = RgbColorSpace.REC709,
    ): Vec3 {
        if (linear.inRange()) return linear
        val y = YCbCr.luma(linear, space)
        val gray = Vec3(y, y, y).clamped()
        var lo = 0.0
        var hi = 1.0
        repeat(32) {
            val mid = (lo + hi) / 2.0
            val candidate = gray + (linear - gray) * mid
            if (candidate.inRange()) lo = mid else hi = mid
        }
        return (gray + (linear - gray) * lo).clamped()
    }

    /** Hard clamp into the unit cube. */
    public fun clamp(linear: Vec3): Vec3 = linear.clamped()

    /**
     * Converts between spaces with desaturate-to-gamut mapping:
     * the safe default for wide-gamut -> narrow-gamut conversion.
     */
    public fun convertWithGamutMapping(
        linear: Vec3,
        from: RgbColorSpace,
        to: RgbColorSpace,
    ): Vec3 {
        val converted = from.convertTo(linear, to)
        return desaturateToGamut(converted, to)
    }

    /** Fraction of [samples] outside the unit cube. */
    public fun outOfGamutFraction(samples: List<Vec3>): Double {
        if (samples.isEmpty()) return 0.0
        return samples.count { !it.inRange() }.toDouble() / samples.size
    }
}

/** HDR metadata helpers (MaxCLL / MaxFALL style measurements). */
public object HdrMetadata {
    /** Maximum content light level (nits) of linear samples. */
    public fun maxCll(
        samples: List<Vec3>,
        space: RgbColorSpace = RgbColorSpace.REC2020,
        linearOneNits: Double = PqTransfer.MAX_NITS,
    ): Double {
        if (samples.isEmpty()) return 0.0
        return samples.maxOf { YCbCr.luma(it, space) } * linearOneNits
    }

    /** Maximum frame-average light level (nits) of linear samples. */
    public fun maxFall(
        samples: List<Vec3>,
        space: RgbColorSpace = RgbColorSpace.REC2020,
        linearOneNits: Double = PqTransfer.MAX_NITS,
    ): Double {
        if (samples.isEmpty()) return 0.0
        return samples.sumOf { YCbCr.luma(it, space) } /
            samples.size * linearOneNits
    }

    /** Percentile luminance (nits), e.g. 99.9 for highlight analysis. */
    public fun percentileNits(
        samples: List<Vec3>,
        percentile: Double,
        space: RgbColorSpace = RgbColorSpace.REC2020,
        linearOneNits: Double = PqTransfer.MAX_NITS,
    ): Double {
        require(percentile in 0.0..100.0) { "percentile in 0..100" }
        if (samples.isEmpty()) return 0.0
        val sorted = samples.map { YCbCr.luma(it, space) }.sorted()
        val index =
            ((percentile / 100.0) * (sorted.size - 1))
                .let { Math.round(it).toInt() }
                .coerceIn(0, sorted.lastIndex)
        return sorted[index] * linearOneNits
    }

    /** Suggested tone-map source peak from content (99.9th percentile). */
    public fun suggestedSourcePeak(samples: List<Vec3>): Double {
        val peak = percentileNits(samples, 99.9)
        return when {
            peak <= 400.0 -> 400.0
            peak <= 1000.0 -> 1000.0
            peak <= 4000.0 -> 4000.0
            else -> 10000.0
        }
    }
}

/** Registry of tone mappers by name. */
public object ToneMappers {
    /** Built-in tone mappers with default parameters. */
    public fun all(): List<ToneMapper> =
        listOf(
            NoToneMap,
            ReinhardToneMap(),
            AcesToneMap,
            HableToneMap(),
            Bt2390ToneMap(),
            ExponentialToneMap(),
            AgxToneMap,
        )

    /** Lookup by name fragment (case-insensitive), or null. */
    public fun byName(name: String): ToneMapper? {
        val key = name.trim().lowercase()
        return when {
            key == "none" || key == "off" -> NoToneMap
            key.startsWith("reinhard") -> ReinhardToneMap()
            key.startsWith("aces") -> AcesToneMap
            key.startsWith("hable") || key.startsWith("uncharted") ->
                HableToneMap()
            key.startsWith("bt2390") || key.startsWith("bt.2390") ->
                Bt2390ToneMap()
            key.startsWith("exp") -> ExponentialToneMap()
            key.startsWith("agx") -> AgxToneMap
            else -> null
        }
    }

    /** Bakes a tone mapper (+ optional gamut clip) into a 3D LUT. */
    public fun bakeToLut(
        mapper: ToneMapper,
        size: Int = 33,
        inputMax: Double = 4.0,
        gamutClip: Boolean = true,
    ): Lut3d =
        Lut3d.bake(
            size = size,
            domainMin = Vec3.ZERO,
            domainMax = Vec3(inputMax, inputMax, inputMax),
            title = mapper.name,
        ) { linear ->
            val mapped = mapper.map(linear)
            if (gamutClip) GamutMapping.softClip(mapped) else mapped
        }

    /** True when the curve is monotonic over [samples] points in 0..max. */
    public fun isMonotonic(
        mapper: ToneMapper,
        maxInput: Double = 16.0,
        samples: Int = 256,
    ): Boolean {
        var previous = mapper.mapLuminance(0.0)
        for (i in 1..samples) {
            val x = maxInput * i / samples
            val y = mapper.mapLuminance(x)
            if (y < previous - 1e-12) return false
            previous = y
        }
        return true
    }

    /** Input value where the curve reaches [output] (bisection). */
    public fun inputForOutput(
        mapper: ToneMapper,
        output: Double,
        maxInput: Double = 100.0,
    ): Double {
        var lo = 0.0
        var hi = maxInput
        repeat(80) {
            val mid = (lo + hi) / 2.0
            if (mapper.mapLuminance(mid) < output) lo = mid else hi = mid
        }
        return (lo + hi) / 2.0
    }

    /** Absolute error helper for curve comparisons. */
    public fun curveDistance(
        a: ToneMapper,
        b: ToneMapper,
        maxInput: Double = 4.0,
        samples: Int = 128,
    ): Double {
        var worst = 0.0
        for (i in 0..samples) {
            val x = maxInput * i / samples
            worst =
                max(
                    worst,
                    abs(a.mapLuminance(x) - b.mapLuminance(x)),
                )
        }
        return min(worst, Double.MAX_VALUE)
    }

    /** Exposure + tone map combined (stops applied first). */
    public fun exposed(
        mapper: ToneMapper,
        stops: Double,
    ): ToneMapper =
        object : ToneMapper {
            override val name: String = "${mapper.name} @ ${stops}ev"

            override fun map(linear: Vec3): Vec3 = mapper.map(applyExposureStops(linear, stops))

            override fun mapLuminance(y: Double): Double = mapper.mapLuminance(y * 2.0.pow(stops))
        }
}
