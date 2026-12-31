package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs

/**
 * Shared vocabulary for number 97 (QA / golden / determinism / perf budgets)
 * and number 98 (observability). Everything here is a pure value type: no
 * wall clock, no ambient randomness, no I/O. Time and seeds are always
 * parameters supplied by the caller, which is what makes a QA run replayable
 * byte for byte on another machine.
 */

/** How bad a finding is. Ordering is significant: [ordinal] is the rank. */
public enum class Severity {
    INFO,
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL,
    ;

    public fun atLeast(other: Severity): Boolean = ordinal >= other.ordinal

    public companion object {
        public fun maxOf(
            a: Severity,
            b: Severity,
        ): Severity = if (a.ordinal >= b.ordinal) a else b

        public fun parse(raw: String): Severity? = entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/** Outcome of one check or of a whole suite. */
public enum class QaVerdict {
    PASS,
    WARN,
    FAIL,
    SKIPPED,
    ERROR,
    ;

    /** Worst-of combination; ERROR outranks FAIL because it hides information. */
    public fun combine(other: QaVerdict): QaVerdict =
        when {
            this == ERROR || other == ERROR -> ERROR
            this == FAIL || other == FAIL -> FAIL
            this == WARN || other == WARN -> WARN
            this == SKIPPED && other == SKIPPED -> SKIPPED
            this == SKIPPED -> other
            other == SKIPPED -> this
            else -> PASS
        }

    public val isBlocking: Boolean get() = this == FAIL || this == ERROR

    public companion object {
        public fun worstOf(verdicts: Iterable<QaVerdict>): QaVerdict = verdicts.fold(PASS) { acc, v -> acc.combine(v) }
    }
}

/**
 * One measured fact attached to a check, e.g. `psnrDb = 41.2 (budget >= 38)`.
 * Keeping the budget next to the value lets reporters explain a failure
 * without re-running the check.
 */
public data class Measurement(
    val name: String,
    val value: Double,
    val unit: String = "",
    val budgetDescription: String = "",
    val withinBudget: Boolean = true,
) {
    init {
        require(name.isNotBlank()) { "measurement name must not be blank" }
        require(!value.isNaN()) { "measurement '$name' must not be NaN" }
    }

    public fun render(): String {
        val base = if (unit.isEmpty()) "$name=$value" else "$name=$value$unit"
        return if (budgetDescription.isEmpty()) base else "$base (budget $budgetDescription)"
    }
}

/** Result of a single named check inside a suite. */
public data class CheckResult(
    val id: String,
    val title: String,
    val verdict: QaVerdict,
    val severity: Severity = Severity.MEDIUM,
    val message: String = "",
    val measurements: List<Measurement> = emptyList(),
    val evidence: Map<String, String> = emptyMap(),
    val durationNanos: Long = 0L,
) {
    init {
        require(id.isNotBlank()) { "check id must not be blank" }
        require(durationNanos >= 0L) { "duration must not be negative" }
    }

    public val failedMeasurements: List<Measurement> get() = measurements.filter { !it.withinBudget }

    public companion object {
        public fun pass(
            id: String,
            title: String,
            measurements: List<Measurement> = emptyList(),
        ): CheckResult = CheckResult(id, title, QaVerdict.PASS, Severity.INFO, "", measurements)

        public fun fail(
            id: String,
            title: String,
            message: String,
            severity: Severity = Severity.HIGH,
            measurements: List<Measurement> = emptyList(),
            evidence: Map<String, String> = emptyMap(),
        ): CheckResult = CheckResult(id, title, QaVerdict.FAIL, severity, message, measurements, evidence)

        public fun warn(
            id: String,
            title: String,
            message: String,
        ): CheckResult = CheckResult(id, title, QaVerdict.WARN, Severity.LOW, message)

        public fun skipped(
            id: String,
            title: String,
            reason: String,
        ): CheckResult = CheckResult(id, title, QaVerdict.SKIPPED, Severity.INFO, reason)

        public fun error(
            id: String,
            title: String,
            cause: Throwable,
        ): CheckResult =
            CheckResult(
                id,
                title,
                QaVerdict.ERROR,
                Severity.CRITICAL,
                "${cause::class.simpleName}: ${cause.message ?: "no message"}",
            )
    }
}

/** Immutable aggregate of a suite run. */
public data class QaReport(
    val suiteName: String,
    val results: List<CheckResult>,
    val startedAtEpochMs: Long = 0L,
) {
    public val verdict: QaVerdict get() = QaVerdict.worstOf(results.map { it.verdict })
    public val passCount: Int get() = results.count { it.verdict == QaVerdict.PASS }
    public val warnCount: Int get() = results.count { it.verdict == QaVerdict.WARN }
    public val failCount: Int get() = results.count { it.verdict == QaVerdict.FAIL }
    public val errorCount: Int get() = results.count { it.verdict == QaVerdict.ERROR }
    public val skippedCount: Int get() = results.count { it.verdict == QaVerdict.SKIPPED }
    public val totalDurationNanos: Long get() = results.sumOf { it.durationNanos }

    /** Failures at or above [minSeverity], worst first, then by id for stable output. */
    public fun blockingFailures(minSeverity: Severity = Severity.LOW): List<CheckResult> =
        results
            .filter { it.verdict.isBlocking && it.severity.atLeast(minSeverity) }
            .sortedWith(compareByDescending<CheckResult> { it.severity.ordinal }.thenBy { it.id })

    public fun byId(id: String): CheckResult? = results.firstOrNull { it.id == id }

    /** CI exit code convention: 0 pass, 1 failures, 2 harness error, 3 warnings-only if strict. */
    public fun exitCode(warningsAsFailures: Boolean = false): Int =
        when {
            errorCount > 0 -> 2
            failCount > 0 -> 1
            warningsAsFailures && warnCount > 0 -> 3
            else -> 0
        }

    public fun summaryLine(): String =
        "$suiteName: ${verdict.name} pass=$passCount warn=$warnCount fail=$failCount " +
            "error=$errorCount skipped=$skippedCount"
}

/** A rectangular region in pixel coordinates, half-open: [x, x+width). */
public data class PixelRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    init {
        require(width >= 0 && height >= 0) { "rect size must not be negative" }
    }

    public val right: Int get() = x + width
    public val bottom: Int get() = y + height
    public val area: Long get() = width.toLong() * height.toLong()
    public val isEmpty: Boolean get() = width == 0 || height == 0

    public fun contains(
        px: Int,
        py: Int,
    ): Boolean = px in x until right && py in y until bottom

    public fun intersect(other: PixelRect): PixelRect {
        val nx = maxOf(x, other.x)
        val ny = maxOf(y, other.y)
        val nr = minOf(right, other.right)
        val nb = minOf(bottom, other.bottom)
        return if (nr <= nx || nb <= ny) PixelRect(nx, ny, 0, 0) else PixelRect(nx, ny, nr - nx, nb - ny)
    }

    public fun union(other: PixelRect): PixelRect {
        if (isEmpty) return other
        if (other.isEmpty) return this
        val nx = minOf(x, other.x)
        val ny = minOf(y, other.y)
        return PixelRect(nx, ny, maxOf(right, other.right) - nx, maxOf(bottom, other.bottom) - ny)
    }

    /** Shrinks by [margin] on every side; never goes negative in size. */
    public fun inset(margin: Int): PixelRect =
        PixelRect(x + margin, y + margin, maxOf(0, width - 2 * margin), maxOf(0, height - 2 * margin))

    public fun overlaps(other: PixelRect): Boolean = !intersect(other).isEmpty

    public companion object {
        public fun fullFrame(
            width: Int,
            height: Int,
        ): PixelRect = PixelRect(0, 0, width, height)

        /** Parses `x,y,w,h`; returns null instead of throwing on bad input. */
        public fun parse(raw: String): PixelRect? {
            val parts = raw.split(',').map { it.trim().toIntOrNull() ?: return null }
            if (parts.size != 4 || parts[2] < 0 || parts[3] < 0) return null
            return PixelRect(parts[0], parts[1], parts[2], parts[3])
        }
    }
}

/** Inclusive numeric range used for budgets such as "LUFS between -15.5 and -13.5". */
public data class DoubleRange(
    val min: Double,
    val max: Double,
) {
    init {
        require(min <= max) { "range min $min > max $max" }
    }

    public operator fun contains(value: Double): Boolean = value in min..max

    public val span: Double get() = max - min
    public val midpoint: Double get() = (min + max) / 2.0

    /** Signed distance outside the range; 0.0 when inside. */
    public fun violation(value: Double): Double =
        when {
            value < min -> value - min
            value > max -> value - max
            else -> 0.0
        }

    public fun clamp(value: Double): Double = value.coerceIn(min, max)

    /** Widens both ends by [fraction] of the span (tolerance slack). */
    public fun widened(fraction: Double): DoubleRange {
        require(fraction >= 0.0) { "fraction must not be negative" }
        val pad = span * fraction
        return DoubleRange(min - pad, max + pad)
    }

    override fun toString(): String = "[$min, $max]"
}

/** Small numeric helpers shared across the package; all deterministic. */
public object QaMath {
    public fun clamp01(value: Double): Double = value.coerceIn(0.0, 1.0)

    public fun lerp(
        a: Double,
        b: Double,
        t: Double,
    ): Double = a + (b - a) * t

    /** Relative difference with a floor so near-zero values do not explode. */
    public fun relativeDifference(
        a: Double,
        b: Double,
        floor: Double = 1e-9,
    ): Double {
        val denom = maxOf(abs(a), abs(b), floor)
        return abs(a - b) / denom
    }

    public fun nearlyEqual(
        a: Double,
        b: Double,
        absTol: Double,
        relTol: Double = 0.0,
    ): Boolean = abs(a - b) <= absTol + relTol * maxOf(abs(a), abs(b))

    public fun mean(values: DoubleArray): Double = if (values.isEmpty()) 0.0 else values.sum() / values.size

    public fun variance(
        values: DoubleArray,
        population: Boolean = true,
    ): Double {
        if (values.isEmpty()) return 0.0
        val m = mean(values)
        var acc = 0.0
        for (v in values) acc += (v - m) * (v - m)
        val denom = if (population) values.size else maxOf(1, values.size - 1)
        return acc / denom
    }

    public fun stdDev(
        values: DoubleArray,
        population: Boolean = true,
    ): Double = kotlin.math.sqrt(variance(values, population))

    /** Linear-interpolated percentile; [p] in 0..100. Input is not mutated. */
    public fun percentile(
        values: DoubleArray,
        p: Double,
    ): Double {
        require(p in 0.0..100.0) { "percentile out of range: $p" }
        if (values.isEmpty()) return 0.0
        val sorted = values.copyOf().also { it.sort() }
        if (sorted.size == 1) return sorted[0]
        val rank = p / 100.0 * (sorted.size - 1)
        val lo = rank.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return lerp(sorted[lo], sorted[hi], rank - lo)
    }

    public fun median(values: DoubleArray): Double = percentile(values, 50.0)

    /** Median absolute deviation, robust against the outliers benchmarks produce. */
    public fun mad(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val med = median(values)
        return median(DoubleArray(values.size) { abs(values[it] - med) })
    }

    /** Formats with a fixed number of decimals, locale-independent (always '.'). */
    public fun formatFixed(
        value: Double,
        decimals: Int,
    ): String {
        require(decimals in 0..12) { "decimals out of range" }
        if (value.isInfinite()) return if (value > 0) "inf" else "-inf"
        if (value.isNaN()) return "nan"
        val scale = Math.pow(10.0, decimals.toDouble())
        val rounded = kotlin.math.round(value * scale) / scale
        val negative = rounded < 0 || (rounded == 0.0 && value < 0)
        val magnitude = abs(rounded)
        val intPart = magnitude.toLong()
        var frac = magnitude - intPart
        val sb = StringBuilder()
        if (negative) sb.append('-')
        sb.append(intPart)
        if (decimals > 0) {
            sb.append('.')
            repeat(decimals) {
                frac *= 10.0
                val digit = frac.toInt().coerceIn(0, 9)
                sb.append('0' + digit)
                frac -= digit
            }
        }
        return sb.toString()
    }
}

/** Minimal JSON string escaping, shared by reporters and structured logging. */
public object JsonEscape {
    public fun escape(raw: String): String {
        val sb = StringBuilder(raw.length + 2)
        for (c in raw) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else ->
                    if (c.code < 0x20) {
                        sb.append("\\u")
                        sb.append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(c)
                    }
            }
        }
        return sb.toString()
    }

    public fun quoted(raw: String): String = "\"" + escape(raw) + "\""

    /** Inverse of [escape] for the escapes we emit; unknown escapes pass through. */
    public fun unescape(raw: String): String {
        if (!raw.contains('\\')) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val n = raw[i + 1]) {
                    'n' -> {
                        sb.append('\n')
                        i += 2
                    }
                    'r' -> {
                        sb.append('\r')
                        i += 2
                    }
                    't' -> {
                        sb.append('\t')
                        i += 2
                    }
                    'b' -> {
                        sb.append('\b')
                        i += 2
                    }
                    'f' -> {
                        sb.append('\u000C')
                        i += 2
                    }
                    '"' -> {
                        sb.append('"')
                        i += 2
                    }
                    '\\' -> {
                        sb.append('\\')
                        i += 2
                    }
                    '/' -> {
                        sb.append('/')
                        i += 2
                    }
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            sb.append(code.toChar())
                            i += 6
                        } else {
                            sb.append(c)
                            i += 1
                        }
                    }
                    else -> {
                        sb.append(n)
                        i += 2
                    }
                }
            } else {
                sb.append(c)
                i += 1
            }
        }
        return sb.toString()
    }
}
