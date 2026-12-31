package com.rotalex.videostudio.core.engine.publish.core

import kotlin.math.abs

/**
 * Deterministic primitives: seeded RNG, stable hashing, slugs and idempotency
 * keys. Everything in the publish package that looks random (retry jitter,
 * experiment assignment, bandit exploration) draws from [SeededRandom] so a
 * decision can be replayed byte for byte from its recorded seed.
 */

/** SplitMix64: tiny, fast, well-distributed; identical on every platform. */
class SeededRandom(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += GOLDEN_GAMMA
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
            val candidate = nextLong() and Long.MAX_VALUE
            if (candidate < limit) return (candidate % bound).toInt()
        }
    }

    fun nextInt(
        from: Int,
        until: Int,
    ): Int {
        require(until > from) { "empty range $from..$until" }
        return from + nextInt(until - from)
    }

    /** Uniform double in [0, 1) with 53 bits of precision. */
    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun nextBoolean(probability: Double = 0.5): Boolean {
        require(probability in 0.0..1.0) { "probability out of range: $probability" }
        return nextDouble() < probability
    }

    /** Approximately normal via Box-Muller; deterministic given the seed. */
    fun nextGaussian(
        mean: Double = 0.0,
        stdDev: Double = 1.0,
    ): Double {
        require(stdDev >= 0.0) { "stdDev must not be negative" }
        var u1 = nextDouble()
        if (u1 <= 0.0) u1 = Double.MIN_VALUE
        val u2 = nextDouble()
        val radius = kotlin.math.sqrt(-2.0 * kotlin.math.ln(u1))
        val angle = 2.0 * kotlin.math.PI * u2
        return mean + stdDev * radius * kotlin.math.cos(angle)
    }

    /** Beta(alpha, beta) sample via gamma draws; used by Thompson sampling. */
    fun nextBeta(
        alpha: Double,
        beta: Double,
    ): Double {
        require(alpha > 0.0 && beta > 0.0) { "beta parameters must be positive" }
        val x = nextGamma(alpha)
        val y = nextGamma(beta)
        return if (x + y == 0.0) 0.5 else x / (x + y)
    }

    /** Gamma(shape, 1) via Marsaglia-Tsang. */
    fun nextGamma(shape: Double): Double {
        require(shape > 0.0) { "shape must be positive" }
        if (shape < 1.0) {
            val boost = nextGamma(shape + 1.0)
            var u = nextDouble()
            if (u <= 0.0) u = Double.MIN_VALUE
            return boost * Math.pow(u, 1.0 / shape)
        }
        val d = shape - 1.0 / 3.0
        val c = 1.0 / kotlin.math.sqrt(9.0 * d)
        while (true) {
            var x = nextGaussian()
            var v = 1.0 + c * x
            if (v <= 0.0) continue
            v = v * v * v
            val u = nextDouble()
            if (u < 1.0 - 0.0331 * x * x * x * x) return d * v
            if (kotlin.math.ln(u) < 0.5 * x * x + d * (1.0 - v + kotlin.math.ln(v))) return d * v
            x = x // loop with a fresh gaussian draw
        }
    }

    fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from an empty list" }
        return items[nextInt(items.size)]
    }

    /** Fisher-Yates shuffle into a new list; the input is untouched. */
    fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    /** Weighted pick; weights must be non-negative with a positive sum. */
    fun weightedIndex(weights: List<Double>): Int {
        require(weights.isNotEmpty()) { "weights must not be empty" }
        require(weights.all { it >= 0.0 }) { "weights must not be negative" }
        val total = weights.sum()
        require(total > 0.0) { "weights must sum to a positive value" }
        var draw = nextDouble() * total
        for ((index, weight) in weights.withIndex()) {
            draw -= weight
            if (draw < 0.0) return index
        }
        return weights.lastIndex
    }

    /** A child generator whose stream is independent of the parent's future draws. */
    fun fork(label: String): SeededRandom = SeededRandom(nextLong() xor StableHash.fnv1a64(label))

    companion object {
        private const val GOLDEN_GAMMA: Long = -7046029254386353131L
        private const val MIX_A: Long = -4658895280553007687L
        private const val MIX_B: Long = -7723592293110705685L

        /** Seed derived from stable string parts, e.g. account + video + platform. */
        fun fromParts(vararg parts: String): SeededRandom = SeededRandom(StableHash.fnv1a64(parts.joinToString("")))
    }
}

/** Hashes that are stable across runs, processes and Kotlin versions. */
object StableHash {
    /** FNV-1a 64 over UTF-8 bytes. */
    fun fnv1a64(text: String): Long {
        var hash = -3750763034362895579L // offset basis
        for (byte in text.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L // FNV prime
        }
        return hash
    }

    fun fnv1a64(bytes: ByteArray): Long {
        var hash = -3750763034362895579L
        for (byte in bytes) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L
        }
        return hash
    }

    /** MurmurHash3-style finalizer: avalanches a weak input hash. */
    fun avalanche(value: Long): Long {
        var z = value
        z = (z xor (z ushr 33)) * -49064778989728563L
        z = (z xor (z ushr 33)) * -4265267296055464877L
        return z xor (z ushr 33)
    }

    /** Uniform bucket in [0, buckets) for experiment assignment. */
    fun bucket(
        key: String,
        buckets: Int,
    ): Int {
        require(buckets > 0) { "buckets must be positive" }
        val mixed = avalanche(fnv1a64(key)) and Long.MAX_VALUE
        return (mixed % buckets).toInt()
    }

    /** Uniform double in [0, 1) derived from a key; stable assignment score. */
    fun unitInterval(key: String): Double = ((avalanche(fnv1a64(key)) ushr 11).toDouble()) / (1L shl 53).toDouble()

    fun hex64(value: Long): String = value.toULong().toString(16).padStart(16, '0')

    fun shortCode(
        text: String,
        length: Int = 8,
    ): String {
        require(length in 1..16) { "length out of range: $length" }
        return hex64(avalanche(fnv1a64(text))).take(length)
    }
}

private val DIACRITICS: Map<Char, Char> =
    buildMap {
        val groups =
            mapOf(
                'a' to "àáâãäåāăąǎȁȃạảấầẩẫậắằẳẵặ",
                'e' to "èéêëēĕėęěȅȇẹẻẽếềểễệ",
                'i' to "ìíîïĩīĭįıǐȉȋịỉ",
                'o' to "òóôõöøōŏőǒȍȏọỏốồổỗộớờởỡợơ",
                'u' to "ùúûüũūŭůűųǔȕȗụủứừửữựư",
                'y' to "ýÿŷỳỵỷỹ",
                'n' to "ñńņňŉǹńṇṉṋ",
                'c' to "çćĉċč",
                's' to "śŝşšș",
                'z' to "źżž",
                'r' to "ŕŗř",
                'l' to "ĺļľŀł",
                'd' to "ďđð",
                't' to "ţťŧț",
                'g' to "ĝğġģ",
                'h' to "ĥħ",
                'j' to "ĵ",
                'k' to "ķ",
                'b' to "ḃḅ",
                'm' to "ḿṁṃ",
                'p' to "ṕṗ",
                'f' to "ḟ",
                'w' to "ŵẁẃẅ",
                'x' to "ẋẍ",
                'v' to "ṽṿ",
            )
        for ((base, variants) in groups) {
            for (variant in variants) {
                put(variant, base)
                put(variant.uppercaseChar(), base.uppercaseChar())
            }
        }
        put('ß', 's')
        put('æ', 'a')
        put('Æ', 'A')
        put('œ', 'o')
        put('Œ', 'O')
    }

/** Strips diacritics for slugs, hashtag normalisation and search keys. */
fun foldDiacritics(text: String): String =
    buildString(text.length) {
        for (char in text) append(DIACRITICS[char] ?: char)
    }

/** URL/file-safe slug: folded, lowercased, non-alphanumerics become dashes. */
fun slugify(
    text: String,
    maxLength: Int = 64,
): String {
    require(maxLength > 0) { "maxLength must be positive" }
    val folded = foldDiacritics(text).lowercase()
    val slug =
        buildString {
            var lastWasDash = true // suppresses a leading dash
            for (char in folded) {
                when {
                    char.isLetterOrDigit() -> {
                        append(char)
                        lastWasDash = false
                    }
                    !lastWasDash -> {
                        append('-')
                        lastWasDash = true
                    }
                }
            }
        }.trim('-')
    if (slug.length <= maxLength) return slug
    val cut = slug.take(maxLength).trimEnd('-')
    val lastDash = cut.lastIndexOf('-')
    // Prefer a word boundary when it keeps at least 60% of the budget.
    return if (lastDash >= maxLength * 3 / 5) cut.take(lastDash) else cut
}

/**
 * Counts user-perceived characters approximately: code points, treating
 * combining marks, variation selectors, ZWJ sequences and regional-indicator
 * pairs (flags) as part of the previous character. Platform caption limits are
 * enforced against this count, never against UTF-16 units, so an emoji-heavy
 * caption is not rejected early nor accepted late.
 */
fun graphemeCount(text: String): Int {
    var count = 0
    var index = 0
    var previousWasZwj = false
    var regionalPending = false
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        when {
            codePoint == 0x200D -> previousWasZwj = true // ZWJ joins the next glyph
            previousWasZwj -> previousWasZwj = false
            isCombining(codePoint) -> Unit // attaches to the previous glyph
            codePoint in 0x1F1E6..0x1F1FF -> { // regional indicator: pairs form one flag
                if (regionalPending) {
                    regionalPending = false
                } else {
                    count++
                    regionalPending = true
                }
            }
            else -> {
                count++
                regionalPending = false
            }
        }
    }
    return count
}

private fun isCombining(codePoint: Int): Boolean =
    codePoint in 0x0300..0x036F ||
        // combining diacritical marks
        codePoint in 0x1AB0..0x1AFF ||
        codePoint in 0x1DC0..0x1DFF ||
        codePoint in 0x20D0..0x20FF ||
        codePoint in 0xFE00..0xFE0F ||
        // variation selectors
        codePoint in 0xFE20..0xFE2F ||
        codePoint in 0x1F3FB..0x1F3FF // emoji skin-tone modifiers

/** Takes at most [maxGraphemes] graphemes without splitting a cluster. */
fun takeGraphemes(
    text: String,
    maxGraphemes: Int,
): String {
    require(maxGraphemes >= 0) { "maxGraphemes must not be negative" }
    if (maxGraphemes == 0) return ""
    var count = 0
    var index = 0
    var previousWasZwj = false
    var regionalPending = false
    while (index < text.length) {
        val start = index
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        val startsNew =
            when {
                codePoint == 0x200D -> {
                    previousWasZwj = true
                    false
                }
                previousWasZwj -> {
                    previousWasZwj = false
                    false
                }
                isCombining(codePoint) -> false
                codePoint in 0x1F1E6..0x1F1FF -> {
                    if (regionalPending) {
                        regionalPending = false
                        false
                    } else {
                        regionalPending = true
                        true
                    }
                }
                else -> {
                    regionalPending = false
                    true
                }
            }
        if (startsNew) {
            count++
            if (count > maxGraphemes) return text.substring(0, start)
        }
    }
    return text
}

/**
 * Idempotency key for one publish attempt target. The same video re-queued for
 * the same platform account and slot produces the same key, so a retried or
 * duplicated job collapses instead of double-posting; changing the caption or
 * the slot deliberately produces a new key.
 */
fun idempotencyKey(
    accountId: String,
    platformId: String,
    videoId: String,
    scheduledEpochSecond: Long,
    captionDigest: String,
): String {
    val material =
        listOf(accountId, platformId, videoId, scheduledEpochSecond.toString(), captionDigest)
            .joinToString("")
    return "pub_" + StableHash.hex64(StableHash.avalanche(StableHash.fnv1a64(material)))
}

/** Digest of caption text used inside idempotency keys and change detection. */
fun textDigest(text: String): String = StableHash.hex64(StableHash.avalanche(StableHash.fnv1a64(text.trim())))

/** Clamps a double into [low, high], mapping NaN to [low] instead of leaking it. */
fun clampDouble(
    value: Double,
    low: Double,
    high: Double,
): Double =
    when {
        value.isNaN() -> low
        value < low -> low
        value > high -> high
        else -> value
    }

/** Safe ratio: zero denominator yields 0.0, never NaN or infinity. */
fun safeRatio(
    numerator: Double,
    denominator: Double,
): Double = if (denominator == 0.0 || numerator.isNaN() || denominator.isNaN()) 0.0 else numerator / denominator

fun safeRatio(
    numerator: Long,
    denominator: Long,
): Double = if (denominator == 0L) 0.0 else numerator.toDouble() / denominator.toDouble()

/** Relative change from [before] to [after]; 0 when [before] is 0. */
fun relativeChange(
    before: Double,
    after: Double,
): Double = if (before == 0.0) 0.0 else (after - before) / abs(before)

/** Rounds to [decimals] places, half away from zero, for report rendering. */
fun roundTo(
    value: Double,
    decimals: Int,
): Double {
    require(decimals in 0..10) { "decimals out of range: $decimals" }
    val factor = Math.pow(10.0, decimals.toDouble())
    return kotlin.math.round(value * factor) / factor
}

/** Fixed-decimal rendering without locale surprises (always a dot). */
fun formatDecimal(
    value: Double,
    decimals: Int = 2,
): String {
    val rounded = roundTo(value, decimals)
    if (decimals == 0) return rounded.toLong().toString()
    val sign = if (rounded < 0) "-" else ""
    val absolute = abs(rounded)
    val whole = absolute.toLong()
    val fraction =
        ((absolute - whole) * Math.pow(10.0, decimals.toDouble()))
            .let { kotlin.math.round(it).toLong() }
    return "$sign$whole.${fraction.toString().padStart(decimals, '0')}"
}

/** Compact count rendering for reports: 999, 1.2k, 3.4M, 5.6B. */
fun formatCompactCount(value: Long): String {
    val sign = if (value < 0) "-" else ""
    val absolute = abs(value).toDouble()
    return when {
        absolute < 1000 -> "$sign${abs(value)}"
        absolute < 1_000_000 -> "$sign${formatDecimal(absolute / 1000, 1)}k"
        absolute < 1_000_000_000 -> "$sign${formatDecimal(absolute / 1_000_000, 1)}M"
        else -> "$sign${formatDecimal(absolute / 1_000_000_000, 1)}B"
    }
}

/** Percentage rendering from a ratio: 0.1234 -> "12.3%". */
fun formatPercent(
    ratio: Double,
    decimals: Int = 1,
): String = formatDecimal(ratio * 100, decimals) + "%"
