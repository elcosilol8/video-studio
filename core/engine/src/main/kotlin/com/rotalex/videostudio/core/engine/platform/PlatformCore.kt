package com.rotalex.videostudio.core.engine.platform

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shared deterministic primitives for the platform package (numbers 101/102).
 *
 * Everything in this package is pure Kotlin/JVM, takes time as a parameter and
 * never reads the wall clock or an unseeded random source. That keeps backups,
 * migrations, update decisions, character animation and design checks
 * reproducible frame by frame and test by test.
 */

/** A platform failure with a stable machine-readable [code]. */
public class PlatformException(
    public val code: String,
    message: String,
) : IllegalArgumentException("$code: $message")

/** Throws [PlatformException] with [code] when [condition] is false. */
public fun platformRequire(
    condition: Boolean,
    code: String,
    message: String,
) {
    if (!condition) throw PlatformException(code, message)
}

/** Clamps [value] into [[low], [high]]; rejects an inverted range. */
public fun clampDouble(
    value: Double,
    low: Double,
    high: Double,
): Double {
    platformRequire(low <= high, "range.inverted", "low $low is above high $high")
    platformRequire(value.isFinite(), "range.not_finite", "value must be finite, was $value")
    return min(high, max(low, value))
}

/** Clamps [value] into the unit interval. */
public fun clamp01(value: Double): Double = clampDouble(value, 0.0, 1.0)

/** Linear interpolation; [t] is clamped so callers cannot extrapolate by accident. */
public fun lerp(
    a: Double,
    b: Double,
    t: Double,
): Double = a + (b - a) * clamp01(t)

/** Smoothstep easing on the unit interval (3t^2 - 2t^3). */
public fun smoothStep(t: Double): Double {
    val x = clamp01(t)
    return x * x * (3.0 - 2.0 * x)
}

/** Smootherstep easing on the unit interval (6t^5 - 15t^4 + 10t^3). */
public fun smootherStep(t: Double): Double {
    val x = clamp01(t)
    return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)
}

/** Inverse linear interpolation: where [value] sits between [a] and [b], clamped. */
public fun inverseLerp(
    a: Double,
    b: Double,
    value: Double,
): Double {
    if (abs(b - a) < 1e-12) return if (value < a) 0.0 else 1.0
    return clamp01((value - a) / (b - a))
}

/** Remaps [value] from one interval to another, clamped at both ends. */
public fun remap(
    value: Double,
    inLow: Double,
    inHigh: Double,
    outLow: Double,
    outHigh: Double,
): Double = lerp(outLow, outHigh, inverseLerp(inLow, inHigh, value))

/**
 * Deterministic SplitMix64 generator. The same seed always yields the same
 * stream on every platform, which is what blink timing, rollout bucketing
 * fallbacks and synthetic test data rely on. Not cryptographic.
 */
public class SeededRandom(
    seed: Long,
) {
    private var state: Long = seed

    /** Next 64-bit value. */
    public fun nextLong(): Long {
        state += GOLDEN_GAMMA
        var z = state
        z = (z xor (z ushr 30)) * MIX_A
        z = (z xor (z ushr 27)) * MIX_B
        return z xor (z ushr 31)
    }

    /** Next value in [0, bound). Rejection sampling avoids modulo bias. */
    public fun nextInt(bound: Int): Int {
        platformRequire(bound > 0, "rng.bound", "bound must be positive, was $bound")
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound)
        while (true) {
            val candidate = nextLong() and Long.MAX_VALUE
            if (candidate < limit) return (candidate % bound).toInt()
        }
    }

    /** Next value in [low, high]. */
    public fun nextIntIn(
        low: Int,
        high: Int,
    ): Int {
        platformRequire(low <= high, "rng.range", "low $low above high $high")
        return low + nextInt(high - low + 1)
    }

    /** Next double in [0, 1) with 53 bits of precision. */
    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    /** Next double in [low, high). */
    public fun nextDoubleIn(
        low: Double,
        high: Double,
    ): Double {
        platformRequire(low <= high, "rng.range", "low $low above high $high")
        return low + nextDouble() * (high - low)
    }

    /** True with probability [p] (clamped). */
    public fun nextBoolean(p: Double): Boolean = nextDouble() < clamp01(p)

    /** Fills [count] bytes deterministically. Never use for keys or nonces in production. */
    public fun nextBytes(count: Int): ByteArray {
        platformRequire(count >= 0, "rng.bytes", "count must not be negative")
        val out = ByteArray(count)
        var index = 0
        while (index < count) {
            var word = nextLong()
            repeat(8) {
                if (index < count) {
                    out[index] = (word and 0xFF).toByte()
                    index++
                }
                word = word ushr 8
            }
        }
        return out
    }

    /** Picks one element; the list must not be empty. */
    public fun <T> pick(items: List<T>): T {
        platformRequire(items.isNotEmpty(), "rng.empty", "cannot pick from an empty list")
        return items[nextInt(items.size)]
    }

    /** Fisher-Yates shuffle copy; the input list is left untouched. */
    public fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    /** Weighted pick; weights must be finite, non-negative and not all zero. */
    public fun <T> pickWeighted(
        items: List<T>,
        weights: List<Double>,
    ): T {
        platformRequire(items.isNotEmpty(), "rng.empty", "cannot pick from an empty list")
        platformRequire(items.size == weights.size, "rng.weights", "items/weights size mismatch")
        platformRequire(weights.all { it.isFinite() && it >= 0.0 }, "rng.weights", "weights must be finite and >= 0")
        val total = weights.sum()
        platformRequire(total > 0.0, "rng.weights", "at least one weight must be positive")
        var roll = nextDouble() * total
        for (i in items.indices) {
            roll -= weights[i]
            if (roll < 0.0) return items[i]
        }
        return items.last()
    }

    public companion object {
        private const val GOLDEN_GAMMA: Long = -7046029254386353131L
        private const val MIX_A: Long = -4658895280553007687L
        private const val MIX_B: Long = -7723592293110705685L

        /** Derives an independent stream for [stream] from a master [seed]. */
        public fun forStream(
            seed: Long,
            stream: String,
        ): SeededRandom = SeededRandom(seed xor stableHash64(stream))
    }
}

/** FNV-1a 64-bit hash of [text]; stable across runs, platforms and Kotlin versions. */
public fun stableHash64(text: String): Long {
    var hash = -3750763034362895579L
    for (byte in text.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 1099511628211L
    }
    return hash
}

/** FNV-1a 64-bit hash of raw [bytes]. */
public fun stableHash64(bytes: ByteArray): Long {
    var hash = -3750763034362895579L
    for (byte in bytes) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 1099511628211L
    }
    return hash
}

/**
 * Deterministic bucket in [0, 10000) for [key] under [salt]. Used for staged
 * rollouts and experiment assignment: the same account always lands in the
 * same bucket, and raising a rollout percentage only ever adds accounts.
 */
public fun bucketOf(
    key: String,
    salt: String,
): Int {
    val hash = stableHash64("$salt\u0000$key")
    return ((hash ushr 16) % 10000L).toInt().let { if (it < 0) it + 10000 else it }
}

private const val HEX_DIGITS: String = "0123456789abcdef"

/** Lower-case hex encoding. */
public fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        out.append(HEX_DIGITS[value ushr 4])
        out.append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

/** Decodes hex (either case); rejects odd length and non-hex characters. */
public fun hexToBytes(hex: String): ByteArray {
    platformRequire(hex.length % 2 == 0, "hex.odd_length", "hex string has odd length ${hex.length}")
    val out = ByteArray(hex.length / 2)
    var i = 0
    while (i < hex.length) {
        val high = hexDigitValue(hex[i])
        val low = hexDigitValue(hex[i + 1])
        platformRequire(high >= 0 && low >= 0, "hex.invalid", "non-hex character at offset $i")
        out[i / 2] = ((high shl 4) or low).toByte()
        i += 2
    }
    return out
}

private fun hexDigitValue(c: Char): Int =
    when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

private const val BASE64URL_ALPHABET: String =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/** Base64url encoding without padding (RFC 4648 section 5), as used in tokens. */
public fun ByteArray.toBase64Url(): String {
    val out = StringBuilder((size + 2) / 3 * 4)
    var i = 0
    while (i + 3 <= size) {
        val word =
            ((this[i].toInt() and 0xFF) shl 16) or
                ((this[i + 1].toInt() and 0xFF) shl 8) or
                (this[i + 2].toInt() and 0xFF)
        out.append(BASE64URL_ALPHABET[(word ushr 18) and 0x3F])
        out.append(BASE64URL_ALPHABET[(word ushr 12) and 0x3F])
        out.append(BASE64URL_ALPHABET[(word ushr 6) and 0x3F])
        out.append(BASE64URL_ALPHABET[word and 0x3F])
        i += 3
    }
    val remaining = size - i
    if (remaining == 1) {
        val word = (this[i].toInt() and 0xFF) shl 16
        out.append(BASE64URL_ALPHABET[(word ushr 18) and 0x3F])
        out.append(BASE64URL_ALPHABET[(word ushr 12) and 0x3F])
    } else if (remaining == 2) {
        val word = ((this[i].toInt() and 0xFF) shl 16) or ((this[i + 1].toInt() and 0xFF) shl 8)
        out.append(BASE64URL_ALPHABET[(word ushr 18) and 0x3F])
        out.append(BASE64URL_ALPHABET[(word ushr 12) and 0x3F])
        out.append(BASE64URL_ALPHABET[(word ushr 6) and 0x3F])
    }
    return out.toString()
}

/** Decodes unpadded base64url; rejects padding, whitespace and foreign alphabets. */
public fun base64UrlToBytes(text: String): ByteArray {
    platformRequire(text.none { it == '=' || it.isWhitespace() }, "b64.padding", "padded/whitespace base64url is not accepted")
    platformRequire(text.length % 4 != 1, "b64.length", "invalid base64url length ${text.length}")
    val values = IntArray(text.length)
    for (i in text.indices) {
        val value = BASE64URL_ALPHABET.indexOf(text[i])
        platformRequire(value >= 0, "b64.invalid", "invalid base64url character '${text[i]}' at $i")
        values[i] = value
    }
    val out = ArrayList<Byte>(text.length * 3 / 4 + 3)
    var i = 0
    while (i + 4 <= text.length) {
        val word = (values[i] shl 18) or (values[i + 1] shl 12) or (values[i + 2] shl 6) or values[i + 3]
        out.add(((word ushr 16) and 0xFF).toByte())
        out.add(((word ushr 8) and 0xFF).toByte())
        out.add((word and 0xFF).toByte())
        i += 4
    }
    val remaining = text.length - i
    if (remaining == 2) {
        val word = (values[i] shl 18) or (values[i + 1] shl 12)
        out.add(((word ushr 16) and 0xFF).toByte())
    } else if (remaining == 3) {
        val word = (values[i] shl 18) or (values[i + 1] shl 12) or (values[i + 2] shl 6)
        out.add(((word ushr 16) and 0xFF).toByte())
        out.add(((word ushr 8) and 0xFF).toByte())
    }
    return ByteArray(out.size) { out[it] }
}

/** Constant-time equality for MACs and digests; length mismatch still scans. */
public fun constantTimeEquals(
    a: ByteArray,
    b: ByteArray,
): Boolean {
    var diff = a.size xor b.size
    val length = max(a.size, b.size)
    for (i in 0 until length) {
        val x = if (i < a.size) a[i].toInt() else 0
        val y = if (i < b.size) b[i].toInt() else 0
        diff = diff or (x xor y)
    }
    return diff == 0
}

/** Constant-time equality for hex/base64url encoded secrets. */
public fun constantTimeEquals(
    a: String,
    b: String,
): Boolean = constantTimeEquals(a.encodeToByteArray(), b.encodeToByteArray())

/**
 * Canonical length-prefixed encoding of string fields. Length prefixes make
 * field boundaries unambiguous, so ("ab", "c") and ("a", "bc") can never
 * collide inside a hash or a signature.
 */
public fun canonicalFields(vararg fields: String): ByteArray {
    val out = ArrayList<Byte>()
    for (field in fields) {
        val bytes = field.encodeToByteArray()
        out.add(((bytes.size ushr 24) and 0xFF).toByte())
        out.add(((bytes.size ushr 16) and 0xFF).toByte())
        out.add(((bytes.size ushr 8) and 0xFF).toByte())
        out.add((bytes.size and 0xFF).toByte())
        for (byte in bytes) out.add(byte)
    }
    return ByteArray(out.size) { out[it] }
}

/** Canonical encoding of a string map: keys sorted, then length-prefixed pairs. */
public fun canonicalMap(map: Map<String, String>): ByteArray {
    val fields = ArrayList<String>(map.size * 2)
    for (key in map.keys.sorted()) {
        fields.add(key)
        fields.add(map.getValue(key))
    }
    return canonicalFields(*fields.toTypedArray())
}

/** A half-open epoch-millisecond window [startMs, endMs). */
public data class TimeWindow(
    public val startMs: Long,
    public val endMs: Long,
) {
    init {
        platformRequire(startMs <= endMs, "window.inverted", "start $startMs is after end $endMs")
    }

    public val durationMs: Long get() = endMs - startMs

    public operator fun contains(epochMs: Long): Boolean = epochMs in startMs until endMs

    public fun overlaps(other: TimeWindow): Boolean = startMs < other.endMs && other.startMs < endMs

    public fun intersection(other: TimeWindow): TimeWindow? {
        val start = max(startMs, other.startMs)
        val end = min(endMs, other.endMs)
        return if (start < end) TimeWindow(start, end) else null
    }

    public fun union(other: TimeWindow): TimeWindow? =
        if (overlaps(other) || endMs == other.startMs || other.endMs == startMs) {
            TimeWindow(min(startMs, other.startMs), max(endMs, other.endMs))
        } else {
            null
        }

    public fun shiftedBy(deltaMs: Long): TimeWindow = TimeWindow(startMs + deltaMs, endMs + deltaMs)

    public fun expandedBy(marginMs: Long): TimeWindow {
        platformRequire(marginMs >= 0, "window.margin", "margin must not be negative")
        return TimeWindow(startMs - marginMs, endMs + marginMs)
    }
}

/** Merges overlapping or touching windows into a minimal sorted list. */
public fun mergeWindows(windows: List<TimeWindow>): List<TimeWindow> {
    if (windows.isEmpty()) return emptyList()
    val sorted = windows.sortedWith(compareBy({ it.startMs }, { it.endMs }))
    val merged = ArrayList<TimeWindow>()
    var current = sorted[0]
    for (window in sorted.drop(1)) {
        val union = current.union(window)
        if (union != null) {
            current = union
        } else {
            merged.add(current)
            current = window
        }
    }
    merged.add(current)
    return merged
}

/** Total covered milliseconds, counting overlaps once. */
public fun coveredMs(windows: List<TimeWindow>): Long = mergeWindows(windows).sumOf { it.durationMs }

/** Identifier shape shared by accounts, projects, backups and bundles. */
public object PlatformIds {
    private val PATTERN = Regex("[a-z0-9][a-z0-9._-]{1,63}")

    public fun isValid(id: String): Boolean = PATTERN.matches(id)

    public fun requireValid(
        id: String,
        what: String,
    ): String {
        platformRequire(isValid(id), "id.invalid", "$what id '$id' must match [a-z0-9][a-z0-9._-]{1,63}")
        return id
    }

    /** Slugifies a display name into a valid id, or fails when nothing survives. */
    public fun slugify(name: String): String {
        val slug =
            name
                .lowercase()
                .map { c -> if (c in 'a'..'z' || c in '0'..'9') c else '-' }
                .joinToString("")
                .replace(Regex("-+"), "-")
                .trim('-')
                .take(64)
                .trim('-')
        platformRequire(slug.length >= 2, "id.slug", "name '$name' does not slugify to a usable id")
        return slug
    }

    /** Deterministic id from a prefix and a seed, e.g. for imported entities. */
    public fun derived(
        prefix: String,
        seedMaterial: String,
    ): String {
        val hash = stableHash64(seedMaterial)
        val suffix = (hash and Long.MAX_VALUE).toString(36).padStart(10, '0').takeLast(10)
        return requireValid("${slugify(prefix)}-$suffix", "derived")
    }
}

/** Human byte size with binary units, for backup and quota reports. */
public fun formatBytes(bytes: Long): String {
    platformRequire(bytes >= 0, "bytes.negative", "byte count must not be negative")
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB", "PiB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val rounded = kotlin.math.round(value * 10.0) / 10.0
    return if (rounded == rounded.toLong().toDouble()) "${rounded.toLong()} ${units[unit]}" else "$rounded ${units[unit]}"
}

/** Parses sizes like "512", "10KiB", "2 MiB", "1.5GiB" into bytes. */
public fun parseBytes(text: String): Long {
    val match =
        Regex("""\s*([0-9]+(?:\.[0-9]+)?)\s*([KMGT]?i?B)?\s*""", RegexOption.IGNORE_CASE)
            .matchEntire(text)
            ?: throw PlatformException("bytes.parse", "cannot parse byte size '$text'")
    val amount = match.groupValues[1].toDouble()
    val unit = match.groupValues[2].uppercase()
    val multiplier =
        when (unit) {
            "", "B" -> 1L
            "KB" -> 1000L
            "MB" -> 1000L * 1000
            "GB" -> 1000L * 1000 * 1000
            "TB" -> 1000L * 1000 * 1000 * 1000
            "KIB" -> 1024L
            "MIB" -> 1024L * 1024
            "GIB" -> 1024L * 1024 * 1024
            "TIB" -> 1024L * 1024 * 1024 * 1024
            else -> throw PlatformException("bytes.unit", "unknown byte unit '$unit'")
        }
    return kotlin.math.round(amount * multiplier).toLong()
}

/** Duration formatting for render/backup reports: "1h 02m 03s", "45s", "250ms". */
public fun formatDurationMs(durationMs: Long): String {
    platformRequire(durationMs >= 0, "duration.negative", "duration must not be negative")
    if (durationMs < 1000) return "${durationMs}ms"
    val totalSeconds = durationMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes.toString().padStart(2, '0')}m ${seconds.toString().padStart(2, '0')}s"
        minutes > 0 -> "${minutes}m ${seconds.toString().padStart(2, '0')}s"
        else -> "${seconds}s"
    }
}
