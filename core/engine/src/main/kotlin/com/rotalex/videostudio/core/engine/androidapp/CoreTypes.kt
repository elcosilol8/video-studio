package com.rotalex.videostudio.core.engine.androidapp

/**
 * Core value types for the Android application model (number 92).
 *
 * Everything in this package is a pure, deterministic model of the Android
 * app: no Android SDK, no wall clock, no unseeded randomness. Time is always
 * passed in as epoch milliseconds, ids are validated value classes and every
 * fallible operation returns [AppResult] instead of throwing across layer
 * boundaries. The real Android shell (Compose UI, WorkManager, Room,
 * DataStore, Media3) plugs in behind the interfaces in LibraryAdapters.kt.
 */

/** Milliseconds since epoch, supplied by the caller. Never read internally. */
public typealias EpochMs = Long

/** Duration in milliseconds. */
public typealias DurationMs = Long

@JvmInline
public value class AccountId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid account id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class ProjectId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid project id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class VideoId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid video id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class RenderJobId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid render job id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class AssetId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid asset id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class DeviceId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid device id" }
    }

    override fun toString(): String = value
}

@JvmInline
public value class OperationId(
    public val value: String,
) {
    init {
        require(isValidId(value)) { "invalid operation id" }
    }

    override fun toString(): String = value
}

/**
 * Ids are opaque but must survive URLs, file names and SQLite text columns
 * without escaping, so the alphabet is deliberately small.
 */
public fun isValidId(value: String): Boolean {
    if (value.length !in 1..128) return false
    if (value.first() == '-' || value.first() == '_' || value.first() == '.') return false
    if (value.contains("..")) return false
    return value.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
}

public fun accountIdOrNull(value: String?): AccountId? = value?.takeIf(::isValidId)?.let(::AccountId)

public fun projectIdOrNull(value: String?): ProjectId? = value?.takeIf(::isValidId)?.let(::ProjectId)

public fun videoIdOrNull(value: String?): VideoId? = value?.takeIf(::isValidId)?.let(::VideoId)

public fun renderJobIdOrNull(value: String?): RenderJobId? = value?.takeIf(::isValidId)?.let(::RenderJobId)

/** Monotonic per-device sequence used to mint deterministic local ids. */
public data class IdSequence(
    public val device: DeviceId,
    public val next: Long,
) {
    init {
        require(next >= 0) { "sequence must not be negative" }
    }

    public fun mint(prefix: String): Pair<String, IdSequence> {
        require(prefix.isNotEmpty() && prefix.all { it.isLetterOrDigit() }) { "bad prefix" }
        val id = "$prefix-${device.value}-$next"
        return id to copy(next = next + 1)
    }

    public fun mintProject(): Pair<ProjectId, IdSequence> {
        val (raw, advanced) = mint("prj")
        return ProjectId(raw) to advanced
    }

    public fun mintVideo(): Pair<VideoId, IdSequence> {
        val (raw, advanced) = mint("vid")
        return VideoId(raw) to advanced
    }

    public fun mintRenderJob(): Pair<RenderJobId, IdSequence> {
        val (raw, advanced) = mint("job")
        return RenderJobId(raw) to advanced
    }

    public fun mintOperation(): Pair<OperationId, IdSequence> {
        val (raw, advanced) = mint("op")
        return OperationId(raw) to advanced
    }

    public fun mintAsset(): Pair<AssetId, IdSequence> {
        val (raw, advanced) = mint("ast")
        return AssetId(raw) to advanced
    }
}

/** Typed failure taxonomy shared by every subsystem of the app model. */
public sealed interface AppError {
    public val code: String
    public val retryable: Boolean

    public data class Validation(
        public val field: String,
        public val reason: String,
    ) : AppError {
        override val code: String = "validation"
        override val retryable: Boolean = false
    }

    public data class NotFound(
        public val what: String,
        public val id: String,
    ) : AppError {
        override val code: String = "not_found"
        override val retryable: Boolean = false
    }

    public data class Unauthorized(
        public val reason: String,
    ) : AppError {
        override val code: String = "unauthorized"
        override val retryable: Boolean = false
    }

    public data class Forbidden(
        public val action: String,
    ) : AppError {
        override val code: String = "forbidden"
        override val retryable: Boolean = false
    }

    public data class Conflict(
        public val detail: String,
    ) : AppError {
        override val code: String = "conflict"
        override val retryable: Boolean = false
    }

    public data class Offline(
        public val queued: Boolean,
    ) : AppError {
        override val code: String = "offline"
        override val retryable: Boolean = true
    }

    public data class Network(
        public val status: Int?,
        public val detail: String,
    ) : AppError {
        override val code: String = "network"
        override val retryable: Boolean =
            status == null || status == 408 || status == 429 || status >= 500
    }

    public data class StorageFull(
        public val neededBytes: Long,
        public val availableBytes: Long,
    ) : AppError {
        override val code: String = "storage_full"
        override val retryable: Boolean = false
    }

    public data class QuotaExceeded(
        public val quota: String,
        public val limit: Long,
    ) : AppError {
        override val code: String = "quota_exceeded"
        override val retryable: Boolean = false
    }

    public data class Cancelled(
        public val byUser: Boolean,
    ) : AppError {
        override val code: String = "cancelled"
        override val retryable: Boolean = false
    }

    public data class Unsupported(
        public val feature: String,
        public val minSdk: Int,
    ) : AppError {
        override val code: String = "unsupported"
        override val retryable: Boolean = false
    }

    public data class Internal(
        public val detail: String,
    ) : AppError {
        override val code: String = "internal"
        override val retryable: Boolean = true
    }
}

/** Result type that keeps failures explicit and exhaustive. */
public sealed interface AppResult<out T> {
    public data class Ok<out T>(
        public val value: T,
    ) : AppResult<T>

    public data class Err(
        public val error: AppError,
    ) : AppResult<Nothing>

    public val isOk: Boolean get() = this is Ok
    public val isErr: Boolean get() = this is Err

    public fun valueOrNull(): T? = (this as? Ok)?.value

    public fun errorOrNull(): AppError? = (this as? Err)?.error

    public fun <R> map(transform: (T) -> R): AppResult<R> =
        when (this) {
            is Ok -> Ok(transform(value))
            is Err -> this
        }

    public fun <R> flatMap(transform: (T) -> AppResult<R>): AppResult<R> =
        when (this) {
            is Ok -> transform(value)
            is Err -> this
        }

    public fun mapError(transform: (AppError) -> AppError): AppResult<T> =
        when (this) {
            is Ok -> this
            is Err -> Err(transform(error))
        }

    public fun onOk(action: (T) -> Unit): AppResult<T> {
        if (this is Ok) action(value)
        return this
    }

    public fun onErr(action: (AppError) -> Unit): AppResult<T> {
        if (this is Err) action(error)
        return this
    }
}

/**
 * Fallback for [AppResult.Err]. An extension, not a member: as a member of
 * the covariant interface it is inherited by `Err : AppResult<Nothing>`,
 * whose bridge method casts the fallback result to Void at runtime.
 */
public fun <T> AppResult<T>.getOrElse(fallback: (AppError) -> T): T =
    when (this) {
        is AppResult.Ok -> value
        is AppResult.Err -> fallback(error)
    }

public fun <T> ok(value: T): AppResult<T> = AppResult.Ok(value)

public fun <T> err(error: AppError): AppResult<T> = AppResult.Err(error)

public fun <T> List<AppResult<T>>.collect(): AppResult<List<T>> {
    val out = ArrayList<T>(size)
    for (item in this) {
        when (item) {
            is AppResult.Ok -> out += item.value
            is AppResult.Err -> return item
        }
    }
    return ok(out)
}

/** Seeded deterministic RNG (SplitMix64). Same seed, same stream, everywhere. */
public class SeededRng(
    seed: Long,
) {
    private var state: Long = seed

    public fun nextLong(): Long {
        state += GOLDEN
        var z = state
        z = (z xor (z ushr 30)) * MIX1
        z = (z xor (z ushr 27)) * MIX2
        return z xor (z ushr 31)
    }

    /** Uniform in [0, bound). */
    public fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        val bits = nextLong() ushr 1
        return (bits % bound).toInt()
    }

    /** Uniform in [0.0, 1.0). */
    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    public fun nextBoolean(probability: Double): Boolean {
        require(probability in 0.0..1.0) { "probability out of range" }
        return nextDouble() < probability
    }

    public fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from empty list" }
        return items[nextInt(items.size)]
    }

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

    /** Deterministic jitter in [-fraction, +fraction] of [base]. */
    public fun jitter(
        base: Long,
        fraction: Double,
    ): Long {
        require(fraction in 0.0..1.0) { "fraction out of range" }
        val span = (base * fraction).toLong()
        if (span == 0L) return base
        return base - span + (nextLong() ushr 1) % (2 * span + 1)
    }

    private companion object {
        const val GOLDEN: Long = -7046029254386353131L
        const val MIX1: Long = -4658895280553007687L
        const val MIX2: Long = -7723592293110705685L
    }
}

/** Exponential backoff with a cap and seeded jitter; pure function of attempt. */
public data class BackoffPolicy(
    public val baseMs: Long = 1_000,
    public val factor: Double = 2.0,
    public val maxMs: Long = 5 * 60_000,
    public val jitterFraction: Double = 0.25,
    public val maxAttempts: Int = 8,
) {
    init {
        require(baseMs > 0) { "base must be positive" }
        require(factor >= 1.0) { "factor must not shrink the delay" }
        require(maxMs >= baseMs) { "cap below base" }
        require(jitterFraction in 0.0..1.0) { "jitter out of range" }
        require(maxAttempts >= 1) { "at least one attempt" }
    }

    /** Delay before retry number [attempt] (1-based: first retry is attempt 1). */
    public fun delayMs(
        attempt: Int,
        rng: SeededRng,
    ): Long {
        require(attempt >= 1) { "attempt is 1-based" }
        var raw = baseMs.toDouble()
        repeat(attempt - 1) { raw *= factor }
        val capped = minOf(raw, maxMs.toDouble()).toLong()
        return rng.jitter(capped, jitterFraction).coerceAtLeast(0)
    }

    public fun shouldRetry(
        attempt: Int,
        error: AppError,
    ): Boolean = error.retryable && attempt < maxAttempts

    public companion object {
        public val SYNC: BackoffPolicy = BackoffPolicy(baseMs = 2_000, maxMs = 15 * 60_000, maxAttempts = 10)
        public val RENDER: BackoffPolicy = BackoffPolicy(baseMs = 5_000, maxMs = 30 * 60_000, maxAttempts = 5)
        public val UPLOAD: BackoffPolicy = BackoffPolicy(baseMs = 3_000, maxMs = 20 * 60_000, maxAttempts = 8)
        public val NONE: BackoffPolicy = BackoffPolicy(baseMs = 1, maxMs = 1, jitterFraction = 0.0, maxAttempts = 1)
    }
}

/** Byte-size helpers used by storage, cache and import planning. */
public object Bytes {
    public const val KB: Long = 1_000
    public const val MB: Long = 1_000_000
    public const val GB: Long = 1_000_000_000
    public const val KIB: Long = 1_024
    public const val MIB: Long = 1_024 * 1_024
    public const val GIB: Long = 1_024 * 1_024 * 1_024

    public fun format(bytes: Long): String {
        require(bytes >= 0) { "negative size" }
        return when {
            bytes < KB -> "$bytes B"
            bytes < MB -> trim1(bytes / 1_000.0) + " KB"
            bytes < GB -> trim1(bytes / 1_000_000.0) + " MB"
            else -> trim1(bytes / 1_000_000_000.0) + " GB"
        }
    }

    private fun trim1(value: Double): String {
        val rounded = (value * 10).toLong()
        val whole = rounded / 10
        val frac = rounded % 10
        return if (frac == 0L) whole.toString() else "$whole.$frac"
    }

    /** Estimated bytes for [seconds] of video at [bitsPerSecond]. */
    public fun forBitrate(
        bitsPerSecond: Long,
        seconds: Double,
    ): Long {
        require(bitsPerSecond >= 0 && seconds >= 0) { "negative input" }
        return (bitsPerSecond * seconds / 8.0).toLong()
    }
}

/** A half-open time interval [startMs, endMs). */
public data class TimeWindow(
    public val startMs: EpochMs,
    public val endMs: EpochMs,
) {
    init {
        require(endMs >= startMs) { "window ends before it starts" }
    }

    public val durationMs: Long get() = endMs - startMs

    public fun contains(atMs: EpochMs): Boolean = atMs in startMs until endMs

    public fun overlaps(other: TimeWindow): Boolean = startMs < other.endMs && other.startMs < endMs

    public fun intersect(other: TimeWindow): TimeWindow? {
        val s = maxOf(startMs, other.startMs)
        val e = minOf(endMs, other.endMs)
        return if (e > s) TimeWindow(s, e) else null
    }

    public fun shiftBy(deltaMs: Long): TimeWindow = TimeWindow(startMs + deltaMs, endMs + deltaMs)
}

/** Clamps a progress fraction into [0,1] and formats it for notifications/UI. */
public data class Progress(
    public val fraction: Double,
) {
    init {
        require(!fraction.isNaN()) { "progress is NaN" }
    }

    public val clamped: Double get() = fraction.coerceIn(0.0, 1.0)
    public val percent: Int get() = (clamped * 100).toInt()
    public val isComplete: Boolean get() = clamped >= 1.0

    public fun label(): String = "$percent%"

    public companion object {
        public val ZERO: Progress = Progress(0.0)
        public val DONE: Progress = Progress(1.0)

        public fun of(
            done: Long,
            total: Long,
        ): Progress = if (total <= 0) ZERO else Progress(done.toDouble() / total.toDouble())

        public fun of(
            done: Int,
            total: Int,
        ): Progress = of(done.toLong(), total.toLong())
    }
}

/**
 * Weighted progress over named phases (e.g. render: prepare/frames/encode).
 * Phase weights need not sum to 1; they are normalised.
 */
public class WeightedProgress(
    phases: List<Pair<String, Double>>,
) {
    private val weights: List<Pair<String, Double>>
    private val values = LinkedHashMap<String, Double>()

    init {
        require(phases.isNotEmpty()) { "at least one phase" }
        require(phases.all { it.second > 0 }) { "weights must be positive" }
        require(phases.map { it.first }.distinct().size == phases.size) { "duplicate phase" }
        val total = phases.sumOf { it.second }
        weights = phases.map { it.first to it.second / total }
        weights.forEach { values[it.first] = 0.0 }
    }

    public fun set(
        phase: String,
        fraction: Double,
    ) {
        require(values.containsKey(phase)) { "unknown phase $phase" }
        values[phase] = fraction.coerceIn(0.0, 1.0)
    }

    public fun phaseFraction(phase: String): Double = values[phase] ?: 0.0

    public fun overall(): Progress = Progress(weights.sumOf { (name, weight) -> weight * (values[name] ?: 0.0) })

    public fun currentPhase(): String =
        weights.firstOrNull { (name, _) -> (values[name] ?: 0.0) < 1.0 }?.first
            ?: weights.last().first

    public fun reset() {
        values.keys.forEach { values[it] = 0.0 }
    }
}

/** Semantic version with the comparison rules the update checker needs. */
public data class SemVer(
    public val major: Int,
    public val minor: Int,
    public val patch: Int,
    public val preRelease: String = "",
) : Comparable<SemVer> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) { "negative version part" }
    }

    override fun compareTo(other: SemVer): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        // A release outranks any of its pre-releases.
        if (preRelease.isEmpty() && other.preRelease.isNotEmpty()) return 1
        if (preRelease.isNotEmpty() && other.preRelease.isEmpty()) return -1
        return preRelease.compareTo(other.preRelease)
    }

    public fun isNewerThan(other: SemVer): Boolean = this > other

    public fun sameMajorAs(other: SemVer): Boolean = major == other.major

    override fun toString(): String = if (preRelease.isEmpty()) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"

    public companion object {
        public fun parse(text: String): SemVer? {
            val trimmed = text.trim().removePrefix("v")
            val main = trimmed.substringBefore('-')
            val pre = trimmed.substringAfter('-', "")
            val parts = main.split('.')
            if (parts.size !in 2..3) return null
            val nums = parts.map { it.toIntOrNull() ?: return null }
            if (nums.any { it < 0 }) return null
            return SemVer(nums[0], nums[1], nums.getOrElse(2) { 0 }, pre)
        }
    }
}

/** Minimal percent-encoding for route arguments and deep links. */
public object UrlCodec {
    private const val HEX = "0123456789ABCDEF"

    public fun encode(value: String): String {
        val out = StringBuilder()
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (c < 128 && (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.' || ch == '~')) {
                out.append(ch)
            } else {
                out.append('%').append(HEX[c shr 4]).append(HEX[c and 0xF])
            }
        }
        return out.toString()
    }

    public fun decode(value: String): String? {
        val bytes = ArrayList<Byte>(value.length)
        var i = 0
        while (i < value.length) {
            when (val ch = value[i]) {
                '%' -> {
                    if (i + 2 >= value.length) return null
                    val hi = HEX.indexOf(value[i + 1].uppercaseChar())
                    val lo = HEX.indexOf(value[i + 2].uppercaseChar())
                    if (hi < 0 || lo < 0) return null
                    bytes += ((hi shl 4) or lo).toByte()
                    i += 3
                }
                '+' -> {
                    bytes += ' '.code.toByte()
                    i++
                }
                else -> {
                    // Re-encode the char so multi-byte input round-trips.
                    ch.toString().encodeToByteArray().forEach { bytes += it }
                    i++
                }
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    /** Parses `a=1&b=two` into an ordered map; malformed pairs are dropped. */
    public fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val key = decode(pair.substringBefore('=')) ?: continue
            val rawValue = pair.substringAfter('=', "")
            val decoded = decode(rawValue) ?: continue
            if (key.isNotEmpty()) out[key] = decoded
        }
        return out
    }

    public fun buildQuery(params: Map<String, String>): String = params.entries.joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
}

/** FNV-1a 64-bit hash: stable across processes, used for cache keys/dedup. */
public fun stableHash(text: String): Long {
    var hash = -3750763034362895579L
    for (byte in text.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= 1099511628211L
    }
    return hash
}

public fun stableHashHex(text: String): String = stableHash(text).toULong().toString(16).padStart(16, '0')

/** Escapes a value for the line-based saved-state codec (see LifecycleRestore). */
public object LineCodec {
    public fun escape(value: String): String =
        buildString {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '=' -> append("\\=")
                    else -> append(ch)
                }
            }
        }

    public fun unescape(value: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch != '\\') {
                out.append(ch)
                i++
                continue
            }
            if (i + 1 >= value.length) return null
            when (value[i + 1]) {
                '\\' -> out.append('\\')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                '=' -> out.append('=')
                else -> return null
            }
            i += 2
        }
        return out.toString()
    }

    /** Serialises ordered key/value pairs as `key=value` lines. */
    public fun encodeMap(map: Map<String, String>): String = map.entries.joinToString("\n") { (k, v) -> "${escape(k)}=${escape(v)}" }

    public fun decodeMap(text: String): Map<String, String>? {
        if (text.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (line in text.split('\n')) {
            if (line.isEmpty()) continue
            val eq = indexOfUnescapedEquals(line) ?: return null
            val key = unescape(line.substring(0, eq)) ?: return null
            val value = unescape(line.substring(eq + 1)) ?: return null
            out[key] = value
        }
        return out
    }

    private fun indexOfUnescapedEquals(line: String): Int? {
        var i = 0
        while (i < line.length) {
            when (line[i]) {
                '\\' -> i += 2
                '=' -> return i
                else -> i++
            }
        }
        return null
    }
}
