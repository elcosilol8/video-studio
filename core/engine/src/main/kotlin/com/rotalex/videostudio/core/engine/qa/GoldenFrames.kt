package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Golden-frame comparison for deterministic renders.
 *
 * A frame is packed ARGB ints, row-major. All metrics are pure functions of
 * the two frames, so a golden approved on one machine judges identically on
 * CI. The metric set is layered on purpose:
 *  - exact mismatch count catches any change at all (determinism gate),
 *  - per-channel tolerance absorbs known rasterizer jitter,
 *  - PSNR / SSIM judge perceptual closeness when a change is intentional,
 *  - perceptual hashes give a cheap "same picture?" pre-filter for corpora,
 *  - region diffs localise *where* a frame moved, which is what a human
 *    reviewing a golden update actually needs.
 */
public class ArgbFrame(
    public val width: Int,
    public val height: Int,
    pixels: IntArray,
) {
    private val data: IntArray = pixels.copyOf()

    init {
        require(width > 0 && height > 0) { "frame size must be positive: ${width}x$height" }
        require(pixels.size == width * height) { "pixel count ${pixels.size} != ${width * height}" }
    }

    public val pixelCount: Int get() = width * height

    public operator fun get(
        x: Int,
        y: Int,
    ): Int {
        require(x in 0 until width && y in 0 until height) { "pixel ($x,$y) outside ${width}x$height" }
        return data[y * width + x]
    }

    public fun pixelsCopy(): IntArray = data.copyOf()

    public fun cropped(rect: PixelRect): ArgbFrame {
        val r = rect.intersect(PixelRect.fullFrame(width, height))
        require(!r.isEmpty) { "crop region is empty" }
        val out = IntArray(r.width * r.height)
        for (row in 0 until r.height) {
            System.arraycopy(data, (r.y + row) * width + r.x, out, row * r.width, r.width)
        }
        return ArgbFrame(r.width, r.height, out)
    }

    /** Box-downscale by an integer factor; remainder columns/rows are dropped. */
    public fun downscaled(factor: Int): ArgbFrame {
        require(factor >= 1) { "factor must be >= 1" }
        if (factor == 1) return ArgbFrame(width, height, data)
        val w = maxOf(1, width / factor)
        val h = maxOf(1, height / factor)
        val out = IntArray(w * h)
        val n = factor * factor
        for (oy in 0 until h) {
            for (ox in 0 until w) {
                var a = 0
                var r = 0
                var g = 0
                var b = 0
                for (dy in 0 until factor) {
                    for (dx in 0 until factor) {
                        val p = data[(oy * factor + dy) * width + ox * factor + dx]
                        a += alphaOf(p)
                        r += redOf(p)
                        g += greenOf(p)
                        b += blueOf(p)
                    }
                }
                out[oy * w + ox] = packArgb(a / n, r / n, g / n, b / n)
            }
        }
        return ArgbFrame(w, h, out)
    }

    /** Rec. 601 luma in 0..255, integer arithmetic so it is bit-stable. */
    public fun lumaAt(
        x: Int,
        y: Int,
    ): Int = lumaOf(get(x, y))

    public fun meanLuma(): Double {
        var acc = 0L
        for (p in data) acc += lumaOf(p)
        return acc.toDouble() / data.size
    }

    public fun isSolidColor(): Boolean {
        val first = data[0]
        return data.all { it == first }
    }

    /** Distinct colour count, capped at [cap] so huge frames stay cheap. */
    public fun distinctColors(cap: Int = 65_536): Int {
        val seen = HashSet<Int>()
        for (p in data) {
            seen.add(p)
            if (seen.size >= cap) return cap
        }
        return seen.size
    }

    override fun equals(other: Any?): Boolean =
        other is ArgbFrame && width == other.width && height == other.height && data.contentEquals(other.data)

    override fun hashCode(): Int = 31 * (31 * width + height) + data.contentHashCode()

    public companion object {
        public fun solid(
            width: Int,
            height: Int,
            argb: Int,
        ): ArgbFrame = ArgbFrame(width, height, IntArray(width * height) { argb })

        public fun of(
            width: Int,
            height: Int,
            pixel: (x: Int, y: Int) -> Int,
        ): ArgbFrame = ArgbFrame(width, height, IntArray(width * height) { i -> pixel(i % width, i / width) })

        public fun alphaOf(p: Int): Int = (p ushr 24) and 0xFF

        public fun redOf(p: Int): Int = (p ushr 16) and 0xFF

        public fun greenOf(p: Int): Int = (p ushr 8) and 0xFF

        public fun blueOf(p: Int): Int = p and 0xFF

        public fun packArgb(
            a: Int,
            r: Int,
            g: Int,
            b: Int,
        ): Int = ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        public fun lumaOf(p: Int): Int = (299 * redOf(p) + 587 * greenOf(p) + 114 * blueOf(p) + 500) / 1000
    }
}

/** Tolerances for a golden comparison. Defaults are exact: determinism first. */
public data class GoldenTolerance(
    /** Per-channel absolute difference still counted as "same pixel". */
    val channelTolerance: Int = 0,
    /** Fraction of pixels allowed beyond [channelTolerance], 0..1. */
    val maxMismatchFraction: Double = 0.0,
    /** Minimum PSNR in dB; null disables the PSNR gate. */
    val minPsnrDb: Double? = null,
    /** Minimum mean SSIM in 0..1; null disables the SSIM gate. */
    val minSsim: Double? = null,
    /** Regions excluded from every metric (timestamps, cursors, avatars). */
    val ignoreRegions: List<PixelRect> = emptyList(),
    /** Alpha participates in the comparison when true. */
    val compareAlpha: Boolean = true,
) {
    init {
        require(channelTolerance in 0..255) { "channelTolerance out of range" }
        require(maxMismatchFraction in 0.0..1.0) { "maxMismatchFraction out of range" }
        minSsim?.let { require(it in 0.0..1.0) { "minSsim out of range" } }
    }

    public companion object {
        public val EXACT: GoldenTolerance = GoldenTolerance()

        /** Typical rasterizer jitter: ±2 per channel, 0.1% of pixels, PSNR 40 dB. */
        public val RASTER_JITTER: GoldenTolerance =
            GoldenTolerance(channelTolerance = 2, maxMismatchFraction = 0.001, minPsnrDb = 40.0)

        /** Intentional visual change review: perceptual gates only. */
        public val PERCEPTUAL: GoldenTolerance =
            GoldenTolerance(channelTolerance = 8, maxMismatchFraction = 0.02, minPsnrDb = 32.0, minSsim = 0.95)
    }
}

/** Full numeric outcome of one golden comparison. */
public data class FrameDiff(
    val width: Int,
    val height: Int,
    val comparedPixels: Long,
    val exactMismatchPixels: Long,
    val toleranceMismatchPixels: Long,
    val maxChannelDelta: Int,
    val meanAbsoluteError: Double,
    val rootMeanSquareError: Double,
    val psnrDb: Double,
    val ssim: Double,
    val mismatchBounds: PixelRect?,
    val verdict: QaVerdict,
    val reasons: List<String>,
) {
    public val mismatchFraction: Double
        get() = if (comparedPixels == 0L) 0.0 else toleranceMismatchPixels.toDouble() / comparedPixels

    public val exactMatch: Boolean get() = exactMismatchPixels == 0L && comparedPixels > 0

    public fun toCheckResult(
        id: String,
        title: String,
    ): CheckResult =
        CheckResult(
            id = id,
            title = title,
            verdict = verdict,
            severity = if (verdict == QaVerdict.FAIL) Severity.HIGH else Severity.INFO,
            message = reasons.joinToString("; "),
            measurements =
                listOf(
                    Measurement("mismatchFraction", mismatchFraction),
                    Measurement("psnrDb", if (psnrDb.isInfinite()) 999.0 else psnrDb, "dB"),
                    Measurement("ssim", ssim),
                    Measurement("maxChannelDelta", maxChannelDelta.toDouble()),
                    Measurement("mae", meanAbsoluteError),
                ),
            evidence =
                mismatchBounds?.let {
                    mapOf("mismatchBounds" to "${it.x},${it.y},${it.width},${it.height}")
                } ?: emptyMap(),
        )
}

public object GoldenCompare {
    /**
     * Compares [actual] against [expected]. Size mismatch is a hard FAIL with
     * zeroed metrics rather than an exception: a resized render is a finding,
     * not a harness crash.
     */
    public fun compare(
        expected: ArgbFrame,
        actual: ArgbFrame,
        tolerance: GoldenTolerance = GoldenTolerance.EXACT,
    ): FrameDiff {
        if (expected.width != actual.width || expected.height != actual.height) {
            return FrameDiff(
                expected.width,
                expected.height,
                0,
                0,
                0,
                255,
                255.0,
                255.0,
                0.0,
                0.0,
                null,
                QaVerdict.FAIL,
                listOf(
                    "size mismatch: expected ${expected.width}x${expected.height}, " +
                        "actual ${actual.width}x${actual.height}",
                ),
            )
        }
        val w = expected.width
        val h = expected.height
        val exp = expected.pixelsCopy()
        val act = actual.pixelsCopy()
        val ignored = BooleanArray(w * h)
        for (region in tolerance.ignoreRegions) {
            val r = region.intersect(PixelRect.fullFrame(w, h))
            for (y in r.y until r.bottom) for (x in r.x until r.right) ignored[y * w + x] = true
        }
        var compared = 0L
        var exactMismatch = 0L
        var tolMismatch = 0L
        var maxDelta = 0
        var absErrSum = 0.0
        var sqErrSum = 0.0
        var channelSamples = 0L
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        val channels = if (tolerance.compareAlpha) 4 else 3
        for (i in exp.indices) {
            if (ignored[i]) continue
            compared++
            val e = exp[i]
            val a = act[i]
            if (e != a) exactMismatch++
            var pixelMax = 0
            for (shift in channelShifts(tolerance.compareAlpha)) {
                val d = abs(((e ushr shift) and 0xFF) - ((a ushr shift) and 0xFF))
                if (d > pixelMax) pixelMax = d
                absErrSum += d
                sqErrSum += d.toDouble() * d
                channelSamples++
            }
            if (pixelMax > maxDelta) maxDelta = pixelMax
            if (pixelMax > tolerance.channelTolerance) {
                tolMismatch++
                val x = i % w
                val y = i / w
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
        }
        val mae = if (channelSamples == 0L) 0.0 else absErrSum / channelSamples
        val mse = if (channelSamples == 0L) 0.0 else sqErrSum / channelSamples
        val rmse = sqrt(mse)
        val psnr = if (mse == 0.0) Double.POSITIVE_INFINITY else 10.0 * log10(255.0 * 255.0 / mse)
        val ssim = ssim(expected, actual, ignored)
        val bounds = if (maxX >= 0) PixelRect(minX, minY, maxX - minX + 1, maxY - minY + 1) else null

        val reasons = mutableListOf<String>()
        val fraction = if (compared == 0L) 0.0 else tolMismatch.toDouble() / compared
        if (compared == 0L) reasons += "no pixels compared (everything ignored)"
        if (fraction > tolerance.maxMismatchFraction) {
            reasons += "mismatch fraction ${QaMath.formatFixed(fraction, 6)} > " +
                QaMath.formatFixed(tolerance.maxMismatchFraction, 6)
        }
        tolerance.minPsnrDb?.let { min ->
            if (psnr < min) reasons += "PSNR ${QaMath.formatFixed(psnr, 2)}dB < ${min}dB"
        }
        tolerance.minSsim?.let { min ->
            if (ssim < min) reasons += "SSIM ${QaMath.formatFixed(ssim, 4)} < $min"
        }
        val verdict = if (reasons.isEmpty()) QaVerdict.PASS else QaVerdict.FAIL
        return FrameDiff(
            w,
            h,
            compared,
            exactMismatch,
            tolMismatch,
            maxDelta,
            mae,
            rmse,
            psnr,
            ssim,
            bounds,
            verdict,
            reasons,
        )
    }

    private fun channelShifts(compareAlpha: Boolean): IntArray = if (compareAlpha) intArrayOf(24, 16, 8, 0) else intArrayOf(16, 8, 0)

    /**
     * Mean SSIM over non-overlapping 8x8 luma blocks (Wang et al. constants
     * for 8-bit range). Blocks fully ignored are skipped; a frame smaller
     * than one block is treated as a single block.
     */
    public fun ssim(
        expected: ArgbFrame,
        actual: ArgbFrame,
        ignored: BooleanArray? = null,
    ): Double {
        require(expected.width == actual.width && expected.height == actual.height) {
            "SSIM needs equal sizes"
        }
        val w = expected.width
        val h = expected.height
        val block = 8
        val c1 = 6.5025 // (0.01*255)^2
        val c2 = 58.5225 // (0.03*255)^2
        var sum = 0.0
        var blocks = 0
        var by = 0
        while (by < h) {
            var bx = 0
            while (bx < w) {
                val bw = minOf(block, w - bx)
                val bh = minOf(block, h - by)
                var n = 0
                var meanE = 0.0
                var meanA = 0.0
                for (y in by until by + bh) {
                    for (x in bx until bx + bw) {
                        if (ignored != null && ignored[y * w + x]) continue
                        meanE += expected.lumaAt(x, y)
                        meanA += actual.lumaAt(x, y)
                        n++
                    }
                }
                if (n > 0) {
                    meanE /= n
                    meanA /= n
                    var varE = 0.0
                    var varA = 0.0
                    var cov = 0.0
                    for (y in by until by + bh) {
                        for (x in bx until bx + bw) {
                            if (ignored != null && ignored[y * w + x]) continue
                            val de = expected.lumaAt(x, y) - meanE
                            val da = actual.lumaAt(x, y) - meanA
                            varE += de * de
                            varA += da * da
                            cov += de * da
                        }
                    }
                    varE /= n
                    varA /= n
                    cov /= n
                    val numerator = (2 * meanE * meanA + c1) * (2 * cov + c2)
                    val denominator = (meanE * meanE + meanA * meanA + c1) * (varE + varA + c2)
                    sum += if (denominator == 0.0) 1.0 else numerator / denominator
                    blocks++
                }
                bx += block
            }
            by += block
        }
        return if (blocks == 0) 1.0 else QaMath.clamp01(sum / blocks)
    }

    /**
     * Per-tile mismatch density on a [cols]x[rows] grid. Reviewers read this
     * as "the change is in the caption band", not as raw pixels.
     */
    public fun tileMismatch(
        expected: ArgbFrame,
        actual: ArgbFrame,
        cols: Int,
        rows: Int,
        channelTolerance: Int = 0,
    ): List<TileDiff> {
        require(cols > 0 && rows > 0) { "grid must be positive" }
        require(expected.width == actual.width && expected.height == actual.height) { "equal sizes required" }
        val w = expected.width
        val h = expected.height
        val out = ArrayList<TileDiff>(cols * rows)
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val x0 = col * w / cols
                val x1 = (col + 1) * w / cols
                val y0 = row * h / rows
                val y1 = (row + 1) * h / rows
                var mismatch = 0L
                var total = 0L
                var maxDelta = 0
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        total++
                        val e = expected[x, y]
                        val a = actual[x, y]
                        var d = 0
                        for (shift in intArrayOf(24, 16, 8, 0)) {
                            val cd = abs(((e ushr shift) and 0xFF) - ((a ushr shift) and 0xFF))
                            if (cd > d) d = cd
                        }
                        if (d > maxDelta) maxDelta = d
                        if (d > channelTolerance) mismatch++
                    }
                }
                out += TileDiff(col, row, PixelRect(x0, y0, x1 - x0, y1 - y0), mismatch, total, maxDelta)
            }
        }
        return out
    }

    /** Amplified absolute-difference visualisation frame (review artifact). */
    public fun diffVisualization(
        expected: ArgbFrame,
        actual: ArgbFrame,
        gain: Int = 4,
    ): ArgbFrame {
        require(expected.width == actual.width && expected.height == actual.height) { "equal sizes required" }
        require(gain >= 1) { "gain must be >= 1" }
        return ArgbFrame.of(expected.width, expected.height) { x, y ->
            val e = expected[x, y]
            val a = actual[x, y]

            fun amp(shift: Int): Int = minOf(255, abs(((e ushr shift) and 0xFF) - ((a ushr shift) and 0xFF)) * gain)
            ArgbFrame.packArgb(255, amp(16), amp(8), amp(0))
        }
    }
}

public data class TileDiff(
    val col: Int,
    val row: Int,
    val rect: PixelRect,
    val mismatchPixels: Long,
    val totalPixels: Long,
    val maxChannelDelta: Int,
) {
    public val mismatchFraction: Double
        get() = if (totalPixels == 0L) 0.0 else mismatchPixels.toDouble() / totalPixels
}

/**
 * Perceptual hashes: 64-bit fingerprints robust to re-encode noise, used to
 * find near-duplicate goldens and to pre-filter a corpus before pixel diffs.
 */
public object PerceptualHash {
    /** Average hash: 8x8 luma vs its mean. */
    public fun aHash(frame: ArgbFrame): Long {
        val small = resizeLuma(frame, 8, 8)
        val mean = small.average()
        var hash = 0L
        for (i in small.indices) if (small[i] >= mean) hash = hash or (1L shl i)
        return hash
    }

    /** Difference hash: horizontal gradient sign on a 9x8 grid. */
    public fun dHash(frame: ArgbFrame): Long {
        val small = resizeLuma(frame, 9, 8)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (small[y * 9 + x] > small[y * 9 + x + 1]) hash = hash or (1L shl bit)
                bit++
            }
        }
        return hash
    }

    public fun hammingDistance(
        a: Long,
        b: Long,
    ): Int = java.lang.Long.bitCount(a xor b)

    /** Similarity in 0..1 from Hamming distance over 64 bits. */
    public fun similarity(
        a: Long,
        b: Long,
    ): Double = 1.0 - hammingDistance(a, b) / 64.0

    /** Box-resize luma to [w]x[h] with fractional edge weights via sampling grid. */
    public fun resizeLuma(
        frame: ArgbFrame,
        w: Int,
        h: Int,
    ): DoubleArray {
        require(w > 0 && h > 0) { "target size must be positive" }
        val out = DoubleArray(w * h)
        for (oy in 0 until h) {
            val y0 = oy * frame.height / h
            val y1 = maxOf(y0 + 1, (oy + 1) * frame.height / h)
            for (ox in 0 until w) {
                val x0 = ox * frame.width / w
                val x1 = maxOf(x0 + 1, (ox + 1) * frame.width / w)
                var acc = 0.0
                var n = 0
                for (y in y0 until minOf(y1, frame.height)) {
                    for (x in x0 until minOf(x1, frame.width)) {
                        acc += frame.lumaAt(x, y)
                        n++
                    }
                }
                out[oy * w + ox] = if (n == 0) 0.0 else acc / n
            }
        }
        return out
    }

    /** Groups frames whose dHash distance is within [maxDistance] (union-find). */
    public fun nearDuplicateGroups(
        frames: List<ArgbFrame>,
        maxDistance: Int,
    ): List<List<Int>> {
        require(maxDistance in 0..64) { "maxDistance out of range" }
        val hashes = frames.map { dHash(it) }
        val parent = IntArray(frames.size) { it }

        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var c = i
            while (parent[c] != r) {
                val next = parent[c]
                parent[c] = r
                c = next
            }
            return r
        }
        for (i in frames.indices) {
            for (j in i + 1 until frames.size) {
                if (hammingDistance(hashes[i], hashes[j]) <= maxDistance) {
                    val ri = find(i)
                    val rj = find(j)
                    if (ri != rj) parent[maxOf(ri, rj)] = minOf(ri, rj)
                }
            }
        }
        return frames.indices
            .groupBy { find(it) }
            .values
            .map { it.sorted() }
            .sortedBy { it.first() }
    }
}

/** Channel histograms and their distance, for palette-drift detection. */
public object HistogramQa {
    public const val BINS: Int = 256

    public fun lumaHistogram(frame: ArgbFrame): LongArray {
        val hist = LongArray(BINS)
        val pixels = frame.pixelsCopy()
        for (p in pixels) hist[ArgbFrame.lumaOf(p)]++
        return hist
    }

    public fun channelHistogram(
        frame: ArgbFrame,
        shift: Int,
    ): LongArray {
        require(shift in intArrayOf(0, 8, 16, 24)) { "shift must be a channel shift" }
        val hist = LongArray(BINS)
        for (p in frame.pixelsCopy()) hist[(p ushr shift) and 0xFF]++
        return hist
    }

    /** Histogram intersection in 0..1 (1 = identical distribution). */
    public fun intersection(
        a: LongArray,
        b: LongArray,
    ): Double {
        require(a.size == b.size) { "histogram sizes differ" }
        val totalA = a.sum().toDouble()
        val totalB = b.sum().toDouble()
        if (totalA == 0.0 || totalB == 0.0) return 0.0
        var acc = 0.0
        for (i in a.indices) acc += minOf(a[i] / totalA, b[i] / totalB)
        return QaMath.clamp01(acc)
    }

    /** Earth-mover style cumulative distance in 0..1 for ordinal bins. */
    public fun cumulativeDistance(
        a: LongArray,
        b: LongArray,
    ): Double {
        require(a.size == b.size) { "histogram sizes differ" }
        val totalA = a.sum().toDouble()
        val totalB = b.sum().toDouble()
        if (totalA == 0.0 || totalB == 0.0) return 1.0
        var cdfA = 0.0
        var cdfB = 0.0
        var acc = 0.0
        for (i in a.indices) {
            cdfA += a[i] / totalA
            cdfB += b[i] / totalB
            acc += abs(cdfA - cdfB)
        }
        return QaMath.clamp01(acc / a.size)
    }

    /** Fraction of pixels at pure black / pure white (crushed highlights check). */
    public fun clippingFractions(frame: ArgbFrame): Pair<Double, Double> {
        var black = 0L
        var white = 0L
        val pixels = frame.pixelsCopy()
        for (p in pixels) {
            val l = ArgbFrame.lumaOf(p)
            if (l == 0) black++
            if (l == 255) white++
        }
        return (black.toDouble() / pixels.size) to (white.toDouble() / pixels.size)
    }
}
