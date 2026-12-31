package com.rotalex.videostudio.core.engine.engine2.core

import java.security.MessageDigest

/**
 * Deterministic primitives for the strict engine.
 *
 * Invariants held by every type in this file:
 *  - no wall clock, no unseeded randomness, no platform locale;
 *  - identical inputs produce byte-identical outputs on any JVM;
 *  - all hashing/encoding is canonical: field order is fixed by the caller,
 *    strings are length-prefixed so concatenation ambiguities cannot occur
 *    (for example ("ab","c") and ("a","bc") never collide).
 */

/** SplitMix64: small, fast, fully specified seeded generator. */
class SeededRng(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += GOLDEN
        var z = state
        z = (z xor (z ushr 30)) * MIX_A
        z = (z xor (z ushr 27)) * MIX_B
        return z xor (z ushr 31)
    }

    /** Uniform in [0, bound). Rejection sampling avoids modulo bias. */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive: $bound" }
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound)
        while (true) {
            val v = nextLong() ushr 1
            if (v < limit) return (v % bound).toInt()
        }
    }

    fun nextInt(
        from: Int,
        until: Int,
    ): Int {
        require(until > from) { "empty range [$from,$until)" }
        return from + nextInt(until - from)
    }

    /** Uniform double in [0,1) built from 53 random bits. */
    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() * (1.0 / (1L shl 53))

    fun nextBoolean(probability: Double): Boolean {
        require(probability in 0.0..1.0) { "probability out of range: $probability" }
        return nextDouble() < probability
    }

    /** Fisher-Yates shuffle of a copy; the input list is never mutated. */
    fun <T> shuffled(input: List<T>): List<T> {
        val out = input.toMutableList()
        for (i in out.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val tmp = out[i]
            out[i] = out[j]
            out[j] = tmp
        }
        return out
    }

    /** Independent child stream, deterministic in (seed, streamId). */
    fun fork(streamId: Long): SeededRng = SeededRng(nextLong() xor (streamId * GOLDEN))

    fun snapshotState(): Long = state

    companion object {
        private const val GOLDEN: Long = -7046029254386353131L // 0x9E3779B97F4A7C15
        private const val MIX_A: Long = -4658895280553007687L // 0xBF58476D1CE4E5B9
        private const val MIX_B: Long = -7723592293110705685L // 0x94D049BB133111EB

        fun fromString(seed: String): SeededRng = SeededRng(Hashing.fnv1a64(seed))
    }
}

object Hashing {
    fun fnv1a64(text: String): Long {
        var hash = -3750763034362895579L // offset basis
        for (b in text.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (b.toLong() and 0xFF)
            hash *= 1099511628211L // FNV prime
        }
        return hash
    }

    fun fnv1a64(bytes: ByteArray): Long {
        var hash = -3750763034362895579L
        for (b in bytes) {
            hash = hash xor (b.toLong() and 0xFF)
            hash *= 1099511628211L
        }
        return hash
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun sha256Hex(bytes: ByteArray): String = hex(sha256(bytes))

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(digits[v ushr 4])
            sb.append(digits[v and 0xF])
        }
        return sb.toString()
    }

    fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val hi = digit(text[2 * i]) ?: return null
            val lo = digit(text[2 * i + 1]) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun digit(c: Char): Int? =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> null
        }

    fun isHex(
        text: String,
        expectedLength: Int,
    ): Boolean = text.length == expectedLength && text.all { digit(it) != null }
}

/**
 * Canonical field writer. Every field is emitted as `tag=len:value;` so a
 * reader can parse unambiguously and two different field tuples can never
 * produce the same byte stream. Tags are restricted to [a-z0-9_].
 */
class CanonicalWriter {
    private val sb = StringBuilder()

    fun field(
        tag: String,
        value: String,
    ): CanonicalWriter {
        require(tag.isNotEmpty() && tag.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) {
            "invalid canonical tag: $tag"
        }
        sb
            .append(tag)
            .append('=')
            .append(value.length)
            .append(':')
            .append(value)
            .append(';')
        return this
    }

    fun field(
        tag: String,
        value: Long,
    ): CanonicalWriter = field(tag, value.toString())

    fun field(
        tag: String,
        value: Int,
    ): CanonicalWriter = field(tag, value.toString())

    fun field(
        tag: String,
        value: Boolean,
    ): CanonicalWriter = field(tag, if (value) "1" else "0")

    /** Doubles are encoded by raw bits: -0.0 and 0.0 stay distinct, NaN is rejected. */
    fun field(
        tag: String,
        value: Double,
    ): CanonicalWriter {
        require(!value.isNaN()) { "NaN has no canonical encoding" }
        return field(tag, value.toRawBits().toString(16))
    }

    fun list(
        tag: String,
        values: List<String>,
    ): CanonicalWriter {
        field(tag + "_n", values.size)
        values.forEachIndexed { i, v -> field(tag + "_" + i, v) }
        return this
    }

    fun build(): String = sb.toString()

    fun bytes(): ByteArray = build().toByteArray(Charsets.UTF_8)

    fun digestHex(): String = Hashing.sha256Hex(bytes())
}

object CanonicalReader {
    data class Parsed(
        val fields: Map<String, String>,
        val order: List<String>,
    )

    /** Strict parser: any malformation returns null instead of guessing. */
    fun parse(text: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        val order = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val eq = text.indexOf('=', i)
            if (eq <= i) return null
            val tag = text.substring(i, eq)
            if (!tag.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) return null
            val colon = text.indexOf(':', eq)
            if (colon < 0) return null
            val len = text.substring(eq + 1, colon).toIntOrNull() ?: return null
            if (len < 0) return null
            val start = colon + 1
            val end = start + len
            if (end >= text.length || text[end] != ';') return null
            if (fields.put(tag, text.substring(start, end)) != null) return null // duplicate tag
            order += tag
            i = end + 1
        }
        return Parsed(fields, order)
    }
}

/** Exact rational arithmetic for frame rates and densities: no float drift. */
data class Rational(
    val numerator: Long,
    val denominator: Long,
) : Comparable<Rational> {
    init {
        require(denominator != 0L) { "zero denominator" }
    }

    fun normalized(): Rational {
        if (numerator == 0L) return ZERO
        val g = gcd(kotlin.math.abs(numerator), kotlin.math.abs(denominator))
        val sign = if (denominator < 0) -1L else 1L
        return Rational(sign * numerator / g, sign * denominator / g)
    }

    operator fun plus(other: Rational): Rational =
        Rational(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator).normalized()

    operator fun minus(other: Rational): Rational =
        Rational(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator).normalized()

    operator fun times(other: Rational): Rational = Rational(numerator * other.numerator, denominator * other.denominator).normalized()

    operator fun div(other: Rational): Rational {
        require(other.numerator != 0L) { "division by zero rational" }
        return Rational(numerator * other.denominator, denominator * other.numerator).normalized()
    }

    operator fun unaryMinus(): Rational = Rational(-numerator, denominator)

    override fun compareTo(other: Rational): Int {
        val left = numerator * other.denominator
        val right = other.numerator * denominator
        // Denominators may be negative before normalization; compare normalized forms.
        val a = normalized()
        val b = other.normalized()
        val l = a.numerator * b.denominator
        val r = b.numerator * a.denominator
        return l.compareTo(r).also { require(left != Long.MIN_VALUE || right != Long.MIN_VALUE) }
    }

    fun toDouble(): Double = numerator.toDouble() / denominator.toDouble()

    /** Floor for possibly negative values, exact. */
    fun floorToLong(): Long {
        val n = normalized()
        return if (n.numerator >= 0) {
            n.numerator / n.denominator
        } else {
            -((-n.numerator + n.denominator - 1) / n.denominator)
        }
    }

    fun ceilToLong(): Long = -(-this).floorToLong()

    /** Round half away from zero, exact. */
    fun roundToLong(): Long {
        val n = normalized()
        val absNum = kotlin.math.abs(n.numerator)
        val q = (2 * absNum + n.denominator) / (2 * n.denominator)
        return if (n.numerator < 0) -q else q
    }

    override fun equals(other: Any?): Boolean =
        other is Rational &&
            normalized().let { a ->
                other.normalized().let { b -> a.numerator == b.numerator && a.denominator == b.denominator }
            }

    override fun hashCode(): Int {
        val n = normalized()
        return 31 * n.numerator.hashCode() + n.denominator.hashCode()
    }

    override fun toString(): String {
        val n = normalized()
        return if (n.denominator == 1L) n.numerator.toString() else "${n.numerator}/${n.denominator}"
    }

    companion object {
        val ZERO = Rational(0, 1)
        val ONE = Rational(1, 1)

        fun of(value: Long): Rational = Rational(value, 1)

        fun parse(text: String): Rational? {
            val parts = text.trim().split('/')
            return when (parts.size) {
                1 -> parts[0].toLongOrNull()?.let { Rational(it, 1) }
                2 -> {
                    val n = parts[0].toLongOrNull() ?: return null
                    val d = parts[1].toLongOrNull() ?: return null
                    if (d == 0L) null else Rational(n, d).normalized()
                }
                else -> null
            }
        }

        /** Best rational approximation with bounded denominator (continued fractions). */
        fun approximate(
            value: Double,
            maxDenominator: Long,
        ): Rational {
            require(maxDenominator >= 1)
            require(value.isFinite())
            var a = value
            var pPrev = 0L
            var p = 1L
            var qPrev = 1L
            var q = 0L
            repeat(64) {
                val term = kotlin.math.floor(a).toLong()
                val pNext = term * p + pPrev
                val qNext = term * q + qPrev
                if (qNext > maxDenominator) return Rational(p, q).normalized()
                pPrev = p
                p = pNext
                qPrev = q
                q = qNext
                val frac = a - term
                if (frac < 1e-12) return Rational(p, q).normalized()
                a = 1.0 / frac
            }
            return Rational(p, q).normalized()
        }

        private fun gcd(
            a: Long,
            b: Long,
        ): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0L) 1L else x
        }
    }
}

object Stats {
    fun median(values: List<Double>): Double {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    /** Nearest-rank percentile, p in (0,100]. */
    fun percentile(
        values: List<Double>,
        p: Double,
    ): Double {
        require(values.isNotEmpty())
        require(p > 0.0 && p <= 100.0)
        val sorted = values.sorted()
        val rank =
            kotlin.math
                .ceil(p / 100.0 * sorted.size)
                .toInt()
                .coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    fun mean(values: List<Double>): Double {
        require(values.isNotEmpty())
        return values.sum() / values.size
    }

    fun variance(values: List<Double>): Double {
        require(values.isNotEmpty())
        val m = mean(values)
        return values.sumOf { (it - m) * (it - m) } / values.size
    }

    fun stdDev(values: List<Double>): Double = kotlin.math.sqrt(variance(values))

    /** Median absolute deviation, robust against outliers. */
    fun mad(values: List<Double>): Double {
        val med = median(values)
        return median(values.map { kotlin.math.abs(it - med) })
    }

    fun trimmedMean(
        values: List<Double>,
        trimFraction: Double,
    ): Double {
        require(values.isNotEmpty())
        require(trimFraction in 0.0..0.45)
        val sorted = values.sorted()
        val cut = (sorted.size * trimFraction).toInt()
        val kept = sorted.subList(cut, sorted.size - cut)
        return mean(kept.ifEmpty { sorted })
    }

    /** Coefficient of variation; 0 for a constant non-zero series. */
    fun coefficientOfVariation(values: List<Double>): Double {
        val m = mean(values)
        if (m == 0.0) return if (stdDev(values) == 0.0) 0.0 else Double.POSITIVE_INFINITY
        return stdDev(values) / kotlin.math.abs(m)
    }

    /**
     * Mann-Whitney U statistic (two-sided normal approximation z-score).
     * Positive z means sample A tends to be larger than sample B.
     */
    fun mannWhitneyZ(
        a: List<Double>,
        b: List<Double>,
    ): Double {
        require(a.isNotEmpty() && b.isNotEmpty())
        val combined = (a.map { it to 0 } + b.map { it to 1 }).sortedBy { it.first }
        var rankSumA = 0.0
        var i = 0
        while (i < combined.size) {
            var j = i
            while (j + 1 < combined.size && combined[j + 1].first == combined[i].first) j++
            val avgRank = (i + j) / 2.0 + 1.0
            for (k in i..j) if (combined[k].second == 0) rankSumA += avgRank
            i = j + 1
        }
        val n1 = a.size.toDouble()
        val n2 = b.size.toDouble()
        val u = rankSumA - n1 * (n1 + 1) / 2.0
        val mu = n1 * n2 / 2.0
        val sigma = kotlin.math.sqrt(n1 * n2 * (n1 + n2 + 1) / 12.0)
        return if (sigma == 0.0) 0.0 else (u - mu) / sigma
    }

    /** Cliff's delta effect size in [-1,1]. */
    fun cliffsDelta(
        a: List<Double>,
        b: List<Double>,
    ): Double {
        require(a.isNotEmpty() && b.isNotEmpty())
        var greater = 0L
        var less = 0L
        for (x in a) {
            for (y in b) {
                if (x > y) {
                    greater++
                } else if (x < y) {
                    less++
                }
            }
        }
        return (greater - less).toDouble() / (a.size.toDouble() * b.size.toDouble())
    }
}

/** Logical (monotonic, caller-supplied) time in milliseconds. Never wall clock. */
@JvmInline
value class LogicalTime(
    val millis: Long,
) : Comparable<LogicalTime> {
    operator fun plus(deltaMillis: Long): LogicalTime = LogicalTime(millis + deltaMillis)

    operator fun minus(other: LogicalTime): Long = millis - other.millis

    override fun compareTo(other: LogicalTime): Int = millis.compareTo(other.millis)

    companion object {
        val ZERO = LogicalTime(0)
    }
}

/** Half-open frame range [start, endExclusive). */
data class FrameRange(
    val start: Long,
    val endExclusive: Long,
) {
    init {
        require(start >= 0) { "frame range start negative: $start" }
        require(endExclusive >= start) { "frame range inverted: [$start,$endExclusive)" }
    }

    val length: Long get() = endExclusive - start
    val isEmpty: Boolean get() = length == 0L

    operator fun contains(frame: Long): Boolean = frame in start until endExclusive

    fun overlaps(other: FrameRange): Boolean = start < other.endExclusive && other.start < endExclusive

    fun intersect(other: FrameRange): FrameRange? {
        val s = maxOf(start, other.start)
        val e = minOf(endExclusive, other.endExclusive)
        return if (e > s) FrameRange(s, e) else null
    }

    fun unionIfContiguous(other: FrameRange): FrameRange? =
        when {
            overlaps(other) || endExclusive == other.start || other.endExclusive == start ->
                FrameRange(minOf(start, other.start), maxOf(endExclusive, other.endExclusive))
            else -> null
        }

    /** Split at an absolute frame; both sides may be empty. */
    fun splitAt(frame: Long): Pair<FrameRange, FrameRange> {
        val cut = frame.coerceIn(start, endExclusive)
        return FrameRange(start, cut) to FrameRange(cut, endExclusive)
    }

    fun shiftedBy(delta: Long): FrameRange = FrameRange(start + delta, endExclusive + delta)

    companion object {
        fun ofLength(
            start: Long,
            length: Long,
        ): FrameRange = FrameRange(start, start + length)

        /** Merge overlapping/contiguous ranges into a minimal sorted list. */
        fun coalesce(ranges: List<FrameRange>): List<FrameRange> {
            val sorted = ranges.filter { !it.isEmpty }.sortedBy { it.start }
            val out = mutableListOf<FrameRange>()
            for (r in sorted) {
                val last = out.lastOrNull()
                val merged = last?.unionIfContiguous(r)
                if (merged != null) out[out.lastIndex] = merged else out += r
            }
            return out
        }

        fun totalLength(ranges: List<FrameRange>): Long = coalesce(ranges).sumOf { it.length }
    }
}

fun Long.clamp(
    min: Long,
    max: Long,
): Long = coerceIn(min, max)

fun Int.clamp(
    min: Int,
    max: Int,
): Int = coerceIn(min, max)

fun Double.clamp(
    min: Double,
    max: Double,
): Double = coerceIn(min, max)

/** Exponential backoff with seeded jitter; deterministic for a given seed. */
class BackoffPolicy(
    val baseMillis: Long,
    val maxMillis: Long,
    val multiplier: Double = 2.0,
    val jitterFraction: Double = 0.25,
    seed: Long = 0L,
) {
    init {
        require(baseMillis > 0 && maxMillis >= baseMillis)
        require(multiplier >= 1.0)
        require(jitterFraction in 0.0..1.0)
    }

    private val rng = SeededRng(seed)

    fun delayForAttempt(attempt: Int): Long {
        require(attempt >= 0)
        var raw = baseMillis.toDouble()
        repeat(attempt) { raw *= multiplier }
        val capped = minOf(raw, maxMillis.toDouble())
        val jitter = capped * jitterFraction * (rng.nextDouble() * 2.0 - 1.0)
        return (capped + jitter).toLong().coerceIn(0L, maxMillis)
    }

    /** Stateless variant: same (attempt, key) always yields the same delay. */
    fun delayForAttempt(
        attempt: Int,
        key: String,
    ): Long {
        val local = SeededRng(Hashing.fnv1a64(key) xor attempt.toLong())
        var raw = baseMillis.toDouble()
        repeat(attempt) { raw *= multiplier }
        val capped = minOf(raw, maxMillis.toDouble())
        val jitter = capped * jitterFraction * (local.nextDouble() * 2.0 - 1.0)
        return (capped + jitter).toLong().coerceIn(0L, maxMillis)
    }
}
