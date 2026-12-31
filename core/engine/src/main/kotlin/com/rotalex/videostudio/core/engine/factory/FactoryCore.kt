package com.rotalex.videostudio.core.engine.factory

/**
 * Shared primitives for the factory domain (accounts, teams, quotas and the
 * per-account catalog). Everything in this package is deterministic: wall
 * clock time is always an explicit epoch-second parameter and any pseudo
 * randomness is derived from a caller supplied seed.
 */

/** Error raised for domain rule violations that callers may surface verbatim. */
class FactoryException(
    val code: FactoryErrorCode,
    message: String,
    val details: Map<String, String> = emptyMap(),
) : IllegalArgumentException(message)

/** Stable, machine readable error codes for the factory surface. */
enum class FactoryErrorCode(
    val httpStatus: Int,
    val retryable: Boolean,
) {
    VALIDATION(400, false),
    NOT_FOUND(404, false),
    CONFLICT(409, false),
    FORBIDDEN(403, false),
    UNAUTHENTICATED(401, false),
    QUOTA_EXCEEDED(429, true),
    RATE_LIMITED(429, true),
    ACCOUNT_SUSPENDED(403, false),
    ACCOUNT_DELETED(410, false),
    INVITATION_EXPIRED(410, false),
    INVITATION_ALREADY_USED(409, false),
    TOKEN_REVOKED(401, false),
    TOKEN_EXPIRED(401, false),
    PLAN_LIMIT(402, false),
    VERSION_CONFLICT(409, true),
    CYCLE_DETECTED(422, false),
    DEPENDENCY_BLOCKED(409, false),
    RETENTION_HOLD(409, false),
    EXPORT_IN_PROGRESS(409, true),
    IMPORT_INVALID(422, false),
    TEMPLATE_INVALID(422, false),
    PARAMETER_INVALID(422, false),
    STORAGE_EXCEEDED(507, false),
    CONCURRENT_LIMIT(429, true),
    OWNERSHIP_REQUIRED(403, false),
    LAST_OWNER(409, false),
    DUPLICATE(409, false),
    STATE_TRANSITION(409, false),
}

/** Result type used where failure is an expected branch, not an exception. */
sealed interface FResult<out T> {
    data class Ok<out T>(
        val value: T,
    ) : FResult<T>

    data class Err<out T>(
        val code: FactoryErrorCode,
        val message: String,
    ) : FResult<T>

    val isOk: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): Err<*>? = this as? Err<*>

    fun <R> map(transform: (T) -> R): FResult<R> =
        when (this) {
            is Ok -> Ok(transform(value))
            is Err -> Err(code, message)
        }

    fun <R> flatMap(transform: (T) -> FResult<R>): FResult<R> =
        when (this) {
            is Ok -> transform(value)
            is Err -> Err(code, message)
        }

    fun getOrThrow(): T =
        when (this) {
            is Ok -> value
            is Err -> throw FactoryException(code, message)
        }

    fun getOrElse(default: () -> @UnsafeVariance T): T =
        when (this) {
            is Ok -> value
            is Err -> default()
        }
}

fun <T> fOk(value: T): FResult<T> = FResult.Ok(value)

fun <T> fErr(
    code: FactoryErrorCode,
    message: String,
): FResult<T> = FResult.Err(code, message)

/** Collects field level validation problems instead of failing on the first. */
class ValidationReport {
    private val problems = mutableListOf<FieldProblem>()

    data class FieldProblem(
        val field: String,
        val message: String,
    )

    fun add(
        field: String,
        message: String,
    ) {
        problems += FieldProblem(field, message)
    }

    fun check(
        condition: Boolean,
        field: String,
        message: String,
    ) {
        if (!condition) add(field, message)
    }

    val isValid: Boolean get() = problems.isEmpty()

    fun problems(): List<FieldProblem> = problems.toList()

    fun throwIfInvalid() {
        if (problems.isNotEmpty()) {
            throw FactoryException(
                FactoryErrorCode.VALIDATION,
                problems.joinToString("; ") { "${it.field}: ${it.message}" },
                problems.associate { it.field to it.message },
            )
        }
    }

    fun <T> toResult(value: T): FResult<T> =
        if (isValid) {
            fOk(value)
        } else {
            fErr(FactoryErrorCode.VALIDATION, problems.joinToString("; ") { "${it.field}: ${it.message}" })
        }
}

/** Identifier kinds; the prefix makes logs and support tickets unambiguous. */
enum class IdKind(
    val prefix: String,
) {
    ACCOUNT("acc"),
    USER("usr"),
    TEAM("tem"),
    MEMBERSHIP("mbr"),
    INVITATION("inv"),
    API_KEY("key"),
    PROJECT("prj"),
    VIDEO("vid"),
    VERSION("ver"),
    TEMPLATE("tpl"),
    TEMPLATE_VERSION("tpv"),
    FOLDER("fld"),
    COLLECTION("col"),
    ASSET("ast"),
    RENDITION("rnd"),
    SHARE_LINK("shr"),
    GRANT("grt"),
    AUDIT("aud"),
    QUOTA_LEDGER("qle"),
    RESERVATION("rsv"),
    SUBSCRIPTION("sub"),
    INVOICE("inv2"),
    COMMENT("cmt"),
    REVIEW("rev"),
    EXPORT("exp"),
    IMPORT("imp"),
    POLICY("pol"),
    ROLE("rol"),
    NOTIFICATION("ntf"),
    TAG("tag"),
    SERIES("ser"),
    WORKSPACE("wsp"),
}

/**
 * Deterministic identifier factory. Ids embed kind, a monotonic counter and a
 * hash of the seed material so tests are reproducible and collisions across
 * kinds are impossible by construction.
 */
class IdFactory(
    private val seed: Long,
) {
    private var counter: Long = 0L

    fun next(kind: IdKind): String {
        counter += 1
        val mixed = mix64(seed xor (counter * -7046029254386353131L) xor kind.ordinal.toLong())
        return kind.prefix + "_" + counter.toString(36).padStart(6, '0') + "_" +
            (mixed and Long.MAX_VALUE).toString(36).padStart(10, '0')
    }

    fun issued(): Long = counter

    companion object {
        fun isWellFormed(
            id: String,
            kind: IdKind,
        ): Boolean {
            val parts = id.split('_')
            return parts.size == 3 &&
                parts[0] == kind.prefix &&
                parts[1].isNotEmpty() &&
                parts[1].all { it.isLetterOrDigit() } &&
                parts[2].isNotEmpty() &&
                parts[2].all { it.isLetterOrDigit() }
        }

        fun kindOf(id: String): IdKind? {
            val prefix = id.substringBefore('_', "")
            return IdKind.entries.firstOrNull { it.prefix == prefix }
        }
    }
}

/** SplitMix64 style mixer; stable across platforms and Kotlin versions. */
fun mix64(input: Long): Long {
    var z = input + -7046029254386353131L
    z = (z xor (z ushr 30)) * -4658895280553007687L
    z = (z xor (z ushr 27)) * -7723592293110705685L
    return z xor (z ushr 31)
}

/** FNV-1a 64 over UTF-8 bytes, rendered as fixed width hex. */
fun fnv1a64Hex(text: String): String {
    var hash = -3750763034362895579L
    for (byte in text.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 1099511628211L
    }
    return (hash and Long.MAX_VALUE).toString(16).padStart(16, '0')
}

/** Seeded deterministic RNG (xoshiro-style state from SplitMix64). */
class SeededRandom(
    seed: Long,
) {
    private var state: Long = mix64(seed)

    fun nextLong(): Long {
        state = mix64(state)
        return state
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return ((nextLong() ushr 1) % bound).toInt()
    }

    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun nextBoolean(probability: Double = 0.5): Boolean {
        require(probability in 0.0..1.0) { "probability out of range" }
        return nextDouble() < probability
    }

    fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from empty list" }
        return items[nextInt(items.size)]
    }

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

    fun token(length: Int): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        return buildString(length) { repeat(length) { append(alphabet[nextInt(alphabet.length)]) } }
    }
}

object TextRules {
    private val slugPattern = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    fun slugify(
        raw: String,
        maxLength: Int = 64,
    ): String {
        val lowered = raw.lowercase()
        val mapped =
            buildString {
                for (ch in lowered) {
                    when {
                        ch in 'a'..'z' || ch in '0'..'9' -> append(ch)
                        ch in "áàäâ" -> append('a')
                        ch in "éèëê" -> append('e')
                        ch in "íìïî" -> append('i')
                        ch in "óòöô" -> append('o')
                        ch in "úùüû" -> append('u')
                        ch == 'ñ' -> append('n')
                        ch == 'ç' -> append('c')
                        else -> append('-')
                    }
                }
            }
        val collapsed = mapped.replace(Regex("-+"), "-").trim('-')
        val truncated = if (collapsed.length > maxLength) collapsed.take(maxLength).trimEnd('-') else collapsed
        return truncated.ifEmpty { "untitled" }
    }

    fun isSlug(value: String): Boolean = value.length in 2..64 && slugPattern.matches(value)

    fun isEmail(value: String): Boolean {
        if (value.length !in 3..254 || value.count { it == '@' } != 1) return false
        val (local, domain) = value.split('@')
        if (local.isEmpty() || local.startsWith('.') || local.endsWith('.') || local.contains("..")) return false
        if (!domain.contains('.') || domain.startsWith('.') || domain.endsWith('.')) return false
        val tld = domain.substringAfterLast('.')
        if (tld.length < 2 || !tld.all { it.isLetter() }) return false
        return value.none { it.isWhitespace() || it.code < 33 }
    }

    fun normalizeEmail(value: String): String = value.trim().lowercase()

    fun emailDomain(value: String): String? = if (isEmail(value)) normalizeEmail(value).substringAfter('@') else null

    fun isHexColor(value: String): Boolean = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$").matches(value)

    fun normalizeHexColor(value: String): String {
        require(isHexColor(value)) { "invalid hex color: $value" }
        val hex = value.removePrefix("#").uppercase()
        return "#" + if (hex.length == 8) hex.take(6) else hex
    }

    /** Relative luminance and contrast ratio per WCAG 2.1. */
    fun contrastRatio(
        first: String,
        second: String,
    ): Double {
        fun luminance(color: String): Double {
            val hex = normalizeHexColor(color).removePrefix("#")

            fun channel(start: Int): Double {
                val srgb = hex.substring(start, start + 2).toInt(16) / 255.0
                return if (srgb <= 0.03928) srgb / 12.92 else Math.pow((srgb + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4)
        }
        val l1 = luminance(first)
        val l2 = luminance(second)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun truncateWords(
        text: String,
        maxLength: Int,
    ): String {
        if (text.length <= maxLength) return text
        val cut = text.take(maxLength)
        val lastSpace = cut.lastIndexOf(' ')
        return (if (lastSpace > maxLength / 2) cut.take(lastSpace) else cut).trimEnd() + "…"
    }

    fun initials(displayName: String): String =
        displayName
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "?" }

    fun levenshtein(
        a: String,
        b: String,
    ): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val tmp = previous
            previous = current
            current = tmp
        }
        return previous[b.length]
    }

    /** 0.0 (unrelated) to 1.0 (identical), based on edit distance. */
    fun similarity(
        a: String,
        b: String,
    ): Double {
        val left = a.lowercase().trim()
        val right = b.lowercase().trim()
        if (left.isEmpty() && right.isEmpty()) return 1.0
        val maxLen = maxOf(left.length, right.length)
        if (maxLen == 0) return 1.0
        return 1.0 - levenshtein(left, right).toDouble() / maxLen
    }

    fun tokenize(text: String): List<String> = slugify(text, 4096).split('-').filter { it.length >= 2 }

    fun escapeJson(text: String): String =
        buildString {
            for (ch in text) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\b' -> append("\\b")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
        }

    fun escapeCsv(text: String): String =
        if (text.any { it == ',' || it == '"' || it == '\n' }) "\"" + text.replace("\"", "\"\"") + "\"" else text

    fun escapeMarkdown(text: String): String = text.replace("\\", "\\\\").replace("|", "\\|").replace("\n", " ")

    fun humanBytes(bytes: Long): String {
        require(bytes >= 0) { "bytes must not be negative" }
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB", "PiB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit += 1
        }
        return "%.2f %s".format(value, units[unit])
    }

    fun humanDuration(seconds: Long): String {
        require(seconds >= 0) { "seconds must not be negative" }
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }

    fun maskEmail(email: String): String {
        if (!isEmail(email)) return "***"
        val local = email.substringBefore('@')
        val domain = email.substringAfter('@')
        val visible = if (local.length <= 2) local.take(1) else local.take(2)
        return "$visible***@$domain"
    }

    fun maskSecret(secret: String): String = if (secret.length <= 8) "********" else secret.take(4) + "…" + secret.takeLast(2)
}

/** Optimistic concurrency token carried by every mutable aggregate. */
data class Revision(
    val value: Long,
) {
    init {
        require(value >= 0) { "revision must not be negative" }
    }

    fun next(): Revision = Revision(value + 1)

    companion object {
        val INITIAL = Revision(0)
    }
}

/** Half open epoch-second interval [start, end). */
data class TimeWindow(
    val startEpochSec: Long,
    val endEpochSec: Long,
) {
    init {
        require(endEpochSec >= startEpochSec) { "window end before start" }
    }

    val durationSec: Long get() = endEpochSec - startEpochSec

    fun contains(epochSec: Long): Boolean = epochSec in startEpochSec until endEpochSec

    fun overlaps(other: TimeWindow): Boolean = startEpochSec < other.endEpochSec && other.startEpochSec < endEpochSec

    fun intersection(other: TimeWindow): TimeWindow? {
        val start = maxOf(startEpochSec, other.startEpochSec)
        val end = minOf(endEpochSec, other.endEpochSec)
        return if (end > start) TimeWindow(start, end) else null
    }

    fun shift(seconds: Long): TimeWindow = TimeWindow(startEpochSec + seconds, endEpochSec + seconds)

    fun expand(seconds: Long): TimeWindow = TimeWindow(startEpochSec - seconds, endEpochSec + seconds)
}

/** Money in minor units; no floating point ever touches billing math. */
data class Money(
    val minorUnits: Long,
    val currency: String,
) {
    init {
        require(currency.length == 3 && currency.all { it.isLetter() }) { "currency must be ISO-4217 alpha-3" }
    }

    operator fun plus(other: Money): Money {
        require(currency == other.currency) { "currency mismatch" }
        return Money(minorUnits + other.minorUnits, currency)
    }

    operator fun minus(other: Money): Money {
        require(currency == other.currency) { "currency mismatch" }
        return Money(minorUnits - other.minorUnits, currency)
    }

    fun times(factor: Int): Money = Money(minorUnits * factor, currency)

    /** Percentage with half-up rounding, e.g. percent(21) for 21% VAT. */
    fun percent(pct: Int): Money {
        val raw = minorUnits * pct
        val rounded = if (raw >= 0) (raw + 50) / 100 else (raw - 50) / 100
        return Money(rounded, currency)
    }

    fun format(): String {
        val sign = if (minorUnits < 0) "-" else ""
        val abs = kotlin.math.abs(minorUnits)
        return "$sign$currency ${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
    }

    companion object {
        fun zero(currency: String): Money = Money(0, currency)
    }
}
