package com.rotalex.videostudio.core.engine.assets2

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Core value types for the media asset management engine (#104).
 *
 * Everything in this package is pure, deterministic Kotlin/JVM: wall-clock
 * time is always an explicit `Long` epoch-millisecond parameter and no
 * randomness is used without a caller supplied seed.
 */

/** Stable identifier of an asset inside one account catalog. */
data class AssetId(
    val value: String,
) {
    init {
        require(isValid(value)) { "invalid asset id: '$value'" }
    }

    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")

        fun isValid(value: String): Boolean = PATTERN.matches(value)

        fun parse(value: String): AssetResult<AssetId> =
            if (isValid(value)) {
                AssetResult.ok(AssetId(value))
            } else {
                AssetResult.err(AssetErrorCode.INVALID_ID, "invalid asset id: '$value'")
            }

        /**
         * Deterministic id derived from content hash and a caller counter,
         * so re-importing the same bytes in the same order yields the same id.
         */
        fun derived(
            hash: ContentHash,
            counter: Long,
        ): AssetId {
            require(counter >= 0) { "counter must be >= 0" }
            return AssetId("a-" + hash.hex.take(24) + "-" + counter.toString(36))
        }
    }
}

/** Identifier of a collection (folder / album / bin) inside a catalog. */
data class CollectionId(
    val value: String,
) {
    init {
        require(AssetId.isValid(value)) { "invalid collection id: '$value'" }
    }

    override fun toString(): String = value
}

/** Identifier of a license record. */
data class LicenseId(
    val value: String,
) {
    init {
        require(AssetId.isValid(value)) { "invalid license id: '$value'" }
    }

    override fun toString(): String = value
}

/** SHA-256 content hash, lower-case hex, exactly 64 characters. */
data class ContentHash(
    val hex: String,
) {
    init {
        require(isValid(hex)) { "invalid sha256 hex: '$hex'" }
    }

    /** Short form for display and file names. */
    fun short(length: Int = 12): String {
        require(length in 4..64) { "short length out of range" }
        return hex.take(length)
    }

    /** Two-level shard path, e.g. `ab/cd/abcd...`, for object storage keys. */
    fun shardPath(): String = hex.substring(0, 2) + "/" + hex.substring(2, 4) + "/" + hex

    fun toBytes(): ByteArray {
        val out = ByteArray(32)
        for (i in 0 until 32) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    override fun toString(): String = hex

    companion object {
        private val PATTERN = Regex("[0-9a-f]{64}")

        fun isValid(hex: String): Boolean = PATTERN.matches(hex)

        fun parse(raw: String): AssetResult<ContentHash> {
            val normalized = raw.trim().lowercase().removePrefix("sha256:")
            return if (isValid(normalized)) {
                AssetResult.ok(ContentHash(normalized))
            } else {
                AssetResult.err(AssetErrorCode.INVALID_HASH, "invalid sha256 hex: '$raw'")
            }
        }

        fun fromBytes(bytes: ByteArray): ContentHash {
            require(bytes.size == 32) { "sha256 digest must be 32 bytes" }
            return ContentHash(bytes.toHex())
        }
    }
}

/** Lower-case hex encoding without separators. */
fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append(digits[v ushr 4])
        sb.append(digits[v and 0x0F])
    }
    return sb.toString()
}

/** Decodes even-length hex; returns null on any invalid character. */
fun hexToBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(hex[i * 2], 16)
        val lo = Character.digit(hex[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

/** Coarse media classification used across catalog, import and planning. */
enum class MediaKind {
    VIDEO,
    AUDIO,
    IMAGE,
    VECTOR,
    ANIMATION,
    FONT,
    SUBTITLE,
    DOCUMENT,
    DATA,
    OTHER,
    ;

    /** True for kinds that normally carry a duration. */
    val isTimed: Boolean get() = this == VIDEO || this == AUDIO || this == ANIMATION

    /** True for kinds that normally carry pixel dimensions. */
    val isVisual: Boolean get() = this == VIDEO || this == IMAGE || this == VECTOR || this == ANIMATION

    companion object {
        fun fromMime(mime: MimeType): MediaKind =
            when (mime.type) {
                "video" -> VIDEO
                "audio" -> AUDIO
                "image" -> if (mime.subtype == "svg+xml") VECTOR else IMAGE
                "font" -> FONT
                "text" ->
                    when (mime.subtype) {
                        "vtt", "srt", "x-subrip" -> SUBTITLE
                        else -> DOCUMENT
                    }
                "application" ->
                    when (mime.subtype) {
                        "x-font-ttf", "x-font-otf", "font-woff", "font-woff2",
                        "vnd.ms-fontobject",
                        -> FONT
                        "x-subrip", "ttml+xml" -> SUBTITLE
                        "pdf", "msword", "rtf" -> DOCUMENT
                        "json", "xml", "zip", "octet-stream" -> DATA
                        else -> OTHER
                    }
                else -> OTHER
            }

        fun fromExtension(extension: String): MediaKind? = MimeRegistry.byExtension(extension)?.let { fromMime(it) }
    }
}

/** Parsed MIME type, parameters stripped, always lower-case. */
data class MimeType(
    val type: String,
    val subtype: String,
) {
    init {
        require(type.isNotEmpty() && subtype.isNotEmpty()) { "empty mime part" }
        require(type == type.lowercase() && subtype == subtype.lowercase()) { "mime must be lower-case" }
    }

    override fun toString(): String = "$type/$subtype"

    val isWildcard: Boolean get() = type == "*" || subtype == "*"

    /** Matches a wildcard pattern (type star) or an exact type. */
    fun matches(pattern: String): Boolean {
        val parsed = parse(pattern) ?: return false
        if (parsed.type != "*" && parsed.type != type) return false
        if (parsed.subtype != "*" && parsed.subtype != subtype) return false
        return true
    }

    companion object {
        private val TOKEN = Regex("[a-z0-9!#$&^_.+\\-*]+")

        fun parse(raw: String): MimeType? {
            val main = raw.substringBefore(';').trim().lowercase()
            val slash = main.indexOf('/')
            if (slash <= 0 || slash == main.length - 1) return null
            val type = main.substring(0, slash)
            val subtype = main.substring(slash + 1)
            if (!TOKEN.matches(type) || !TOKEN.matches(subtype)) return null
            return MimeType(type, subtype)
        }

        val OCTET_STREAM = MimeType("application", "octet-stream")
    }
}

/**
 * Built-in MIME registry for the formats a video factory ingests.
 * Extension keys are lower-case without the dot.
 */
object MimeRegistry {
    private val byExtensionMap: Map<String, String> =
        mapOf(
            "mp4" to "video/mp4",
            "m4v" to "video/mp4",
            "mov" to "video/quicktime",
            "webm" to "video/webm",
            "mkv" to "video/x-matroska",
            "avi" to "video/x-msvideo",
            "mpg" to "video/mpeg",
            "mpeg" to "video/mpeg",
            "ts" to "video/mp2t",
            "mts" to "video/mp2t",
            "m2ts" to "video/mp2t",
            "wmv" to "video/x-ms-wmv",
            "flv" to "video/x-flv",
            "3gp" to "video/3gpp",
            "ogv" to "video/ogg",
            "mxf" to "application/mxf",
            "prores" to "video/quicktime",
            "mp3" to "audio/mpeg",
            "wav" to "audio/wav",
            "wave" to "audio/wav",
            "flac" to "audio/flac",
            "ogg" to "audio/ogg",
            "oga" to "audio/ogg",
            "opus" to "audio/opus",
            "m4a" to "audio/mp4",
            "aac" to "audio/aac",
            "aif" to "audio/aiff",
            "aiff" to "audio/aiff",
            "wma" to "audio/x-ms-wma",
            "mid" to "audio/midi",
            "midi" to "audio/midi",
            "amr" to "audio/amr",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "avif" to "image/avif",
            "heic" to "image/heic",
            "heif" to "image/heif",
            "bmp" to "image/bmp",
            "tif" to "image/tiff",
            "tiff" to "image/tiff",
            "ico" to "image/x-icon",
            "svg" to "image/svg+xml",
            "psd" to "image/vnd.adobe.photoshop",
            "exr" to "image/x-exr",
            "hdr" to "image/vnd.radiance",
            "dng" to "image/x-adobe-dng",
            "cr2" to "image/x-canon-cr2",
            "nef" to "image/x-nikon-nef",
            "ttf" to "font/ttf",
            "otf" to "font/otf",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "eot" to "application/vnd.ms-fontobject",
            "srt" to "application/x-subrip",
            "vtt" to "text/vtt",
            "ass" to "text/x-ssa",
            "ssa" to "text/x-ssa",
            "ttml" to "application/ttml+xml",
            "sbv" to "text/sbv",
            "lrc" to "text/lrc",
            "pdf" to "application/pdf",
            "txt" to "text/plain",
            "md" to "text/markdown",
            "json" to "application/json",
            "xml" to "application/xml",
            "csv" to "text/csv",
            "zip" to "application/zip",
            "tar" to "application/x-tar",
            "gz" to "application/gzip",
            "lottie" to "application/json",
            "cube" to "text/x-cube-lut",
            "3dl" to "text/x-3dl-lut",
            "cube32" to "application/octet-stream",
        )

    private val canonicalExtension: Map<String, String> =
        mapOf(
            "video/mp4" to "mp4",
            "video/quicktime" to "mov",
            "video/webm" to "webm",
            "video/x-matroska" to "mkv",
            "video/mpeg" to "mpg",
            "video/mp2t" to "ts",
            "audio/mpeg" to "mp3",
            "audio/wav" to "wav",
            "audio/flac" to "flac",
            "audio/ogg" to "ogg",
            "audio/opus" to "opus",
            "audio/mp4" to "m4a",
            "audio/aac" to "aac",
            "audio/aiff" to "aiff",
            "image/png" to "png",
            "image/jpeg" to "jpg",
            "image/gif" to "gif",
            "image/webp" to "webp",
            "image/avif" to "avif",
            "image/heic" to "heic",
            "image/bmp" to "bmp",
            "image/tiff" to "tiff",
            "image/svg+xml" to "svg",
            "font/ttf" to "ttf",
            "font/otf" to "otf",
            "font/woff" to "woff",
            "font/woff2" to "woff2",
            "text/vtt" to "vtt",
            "application/x-subrip" to "srt",
            "application/pdf" to "pdf",
            "application/json" to "json",
            "application/zip" to "zip",
        )

    fun byExtension(extension: String): MimeType? {
        val ext = extension.trim().lowercase().removePrefix(".")
        val mime = byExtensionMap[ext] ?: return null
        return MimeType.parse(mime)
    }

    fun extensionFor(mime: MimeType): String? = canonicalExtension[mime.toString()]

    fun extensionsFor(mime: MimeType): List<String> =
        byExtensionMap.entries
            .filter { it.value == mime.toString() }
            .map { it.key }
            .sorted()

    fun knownExtensions(): Set<String> = byExtensionMap.keys

    fun isKnownExtension(extension: String): Boolean = extension.trim().lowercase().removePrefix(".") in byExtensionMap

    /** Extension of a file name, lower-case, empty when there is none. */
    fun extensionOf(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return ""
        return base.substring(dot + 1).lowercase()
    }

    /** File name without its final extension. */
    fun stemOf(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        return if (dot <= 0) base else base.substring(0, dot)
    }
}

/** Machine-readable error codes for the whole package. */
enum class AssetErrorCode {
    INVALID_ID,
    INVALID_HASH,
    INVALID_NAME,
    INVALID_MIME,
    NOT_FOUND,
    ALREADY_EXISTS,
    VERSION_CONFLICT,
    VALIDATION_FAILED,
    QUOTA_EXCEEDED,
    LICENSE_VIOLATION,
    UNSUPPORTED_FORMAT,
    CORRUPT_DATA,
    REFERENCED,
    ILLEGAL_STATE,
    PARSE_ERROR,
    TOO_LARGE,
    EMPTY_FILE,
    DUPLICATE_CONTENT,
}

/** One structured error; [details] carries field-level messages. */
data class AssetError(
    val code: AssetErrorCode,
    val message: String,
    val details: List<String> = emptyList(),
) {
    override fun toString(): String =
        if (details.isEmpty()) {
            "$code: $message"
        } else {
            "$code: $message [${details.joinToString("; ")}]"
        }
}

/** Result type used instead of exceptions for expected failures. */
sealed interface AssetResult<out T> {
    data class Ok<out T>(
        val value: T,
    ) : AssetResult<T>

    data class Err(
        val error: AssetError,
    ) : AssetResult<Nothing>

    val isOk: Boolean get() = this is Ok
    val isErr: Boolean get() = this is Err

    fun getOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): AssetError? = (this as? Err)?.error

    fun <R> map(transform: (T) -> R): AssetResult<R> =
        when (this) {
            is Ok -> Ok(transform(value))
            is Err -> this
        }

    fun <R> flatMap(transform: (T) -> AssetResult<R>): AssetResult<R> =
        when (this) {
            is Ok -> transform(value)
            is Err -> this
        }

    companion object {
        fun <T> ok(value: T): AssetResult<T> = Ok(value)

        fun err(
            code: AssetErrorCode,
            message: String,
            details: List<String> = emptyList(),
        ): AssetResult<Nothing> = Err(AssetError(code, message, details))
    }
}

/** Value of an Ok, or [fallback] applied to the error. */
fun <T> AssetResult<T>.getOrElse(fallback: (AssetError) -> T): T =
    when (this) {
        is AssetResult.Ok -> value
        is AssetResult.Err -> fallback(error)
    }

/** Collects the values of all Ok results, or the first error. */
fun <T> List<AssetResult<T>>.allOrFirstError(): AssetResult<List<T>> {
    val values = ArrayList<T>(size)
    for (result in this) {
        when (result) {
            is AssetResult.Ok -> values.add(result.value)
            is AssetResult.Err -> return result
        }
    }
    return AssetResult.ok(values)
}

/** Severity of a validation finding. */
enum class IssueSeverity { INFO, WARNING, ERROR, BLOCKER }

/** One validation finding tied to a field or stage. */
data class ValidationIssue(
    val severity: IssueSeverity,
    val code: String,
    val field: String,
    val message: String,
) {
    val isBlocking: Boolean get() = severity == IssueSeverity.BLOCKER || severity == IssueSeverity.ERROR
}

/** Aggregate of validation findings with convenience predicates. */
data class ValidationReport(
    val issues: List<ValidationIssue> = emptyList(),
) {
    val hasBlockers: Boolean get() = issues.any { it.severity == IssueSeverity.BLOCKER }
    val hasErrors: Boolean get() = issues.any { it.isBlocking }
    val warnings: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.WARNING }
    val errors: List<ValidationIssue> get() = issues.filter { it.isBlocking }
    val isClean: Boolean get() = issues.isEmpty()

    fun plus(other: ValidationReport): ValidationReport = ValidationReport(issues + other.issues)

    fun codes(): List<String> = issues.map { it.code }

    companion object {
        val CLEAN = ValidationReport()
    }
}

/** Mutable collector used by validators. */
class IssueCollector {
    private val issues = ArrayList<ValidationIssue>()

    fun info(
        code: String,
        field: String,
        message: String,
    ) {
        issues.add(ValidationIssue(IssueSeverity.INFO, code, field, message))
    }

    fun warning(
        code: String,
        field: String,
        message: String,
    ) {
        issues.add(ValidationIssue(IssueSeverity.WARNING, code, field, message))
    }

    fun error(
        code: String,
        field: String,
        message: String,
    ) {
        issues.add(ValidationIssue(IssueSeverity.ERROR, code, field, message))
    }

    fun blocker(
        code: String,
        field: String,
        message: String,
    ) {
        issues.add(ValidationIssue(IssueSeverity.BLOCKER, code, field, message))
    }

    fun addAll(report: ValidationReport) {
        issues.addAll(report.issues)
    }

    fun check(
        condition: Boolean,
        code: String,
        field: String,
        message: String,
    ) {
        if (!condition) error(code, field, message)
    }

    fun build(): ValidationReport = ValidationReport(issues.toList())
}

/** Pixel dimensions with aspect helpers. */
data class Dimensions(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "dimensions must be positive" }
    }

    val pixels: Long get() = width.toLong() * height.toLong()
    val megapixels: Double get() = pixels / 1_000_000.0
    val aspectRatio: Double get() = width.toDouble() / height.toDouble()
    val isLandscape: Boolean get() = width > height
    val isPortrait: Boolean get() = height > width
    val isSquare: Boolean get() = width == height
    val longEdge: Int get() = maxOf(width, height)
    val shortEdge: Int get() = minOf(width, height)

    /** Reduced aspect fraction, e.g. 1920x1080 -> 16:9. */
    fun aspectFraction(): Pair<Int, Int> {
        val g = gcd(width, height)
        return (width / g) to (height / g)
    }

    fun aspectLabel(): String {
        val (w, h) = aspectFraction()
        return "$w:$h"
    }

    /** Nearest common aspect label within [tolerance], or the exact fraction. */
    fun commonAspectLabel(tolerance: Double = 0.02): String {
        val common =
            listOf(
                "9:16" to 9.0 / 16.0,
                "3:4" to 0.75,
                "1:1" to 1.0,
                "4:5" to 0.8,
                "4:3" to 4.0 / 3.0,
                "3:2" to 1.5,
                "16:9" to 16.0 / 9.0,
                "21:9" to 21.0 / 9.0,
                "2.39:1" to 2.39,
                "5:4" to 1.25,
            )
        val ratio = aspectRatio
        val best = common.minByOrNull { abs(it.second - ratio) }
        return if (best != null && abs(best.second - ratio) <= tolerance) {
            best.first
        } else {
            aspectLabel()
        }
    }

    /** Scales to fit inside [maxWidth]x[maxHeight], never upscaling unless allowed. */
    fun fitWithin(
        maxWidth: Int,
        maxHeight: Int,
        allowUpscale: Boolean = false,
    ): Dimensions {
        require(maxWidth > 0 && maxHeight > 0) { "bounds must be positive" }
        var scale = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
        if (!allowUpscale) scale = minOf(scale, 1.0)
        val w = maxOf(1, (width * scale).roundToLong().toInt())
        val h = maxOf(1, (height * scale).roundToLong().toInt())
        return Dimensions(w, h)
    }

    /** Scales so the long edge equals [targetLongEdge] (downscale only by default). */
    fun scaleToLongEdge(
        targetLongEdge: Int,
        allowUpscale: Boolean = false,
    ): Dimensions {
        require(targetLongEdge > 0) { "target must be positive" }
        if (!allowUpscale && longEdge <= targetLongEdge) return this
        val scale = targetLongEdge.toDouble() / longEdge
        return Dimensions(
            maxOf(1, (width * scale).roundToLong().toInt()),
            maxOf(1, (height * scale).roundToLong().toInt()),
        )
    }

    /** Rounds both edges down to even numbers (codec requirement), min 2. */
    fun evenAligned(): Dimensions = Dimensions(maxOf(2, width - width % 2), maxOf(2, height - height % 2))

    fun rotated(degrees: Int): Dimensions {
        val normalized = ((degrees % 360) + 360) % 360
        return if (normalized == 90 || normalized == 270) Dimensions(height, width) else this
    }

    override fun toString(): String = "${width}x$height"

    companion object {
        fun parse(raw: String): Dimensions? {
            val parts = raw.trim().lowercase().split("x", "×", "*")
            if (parts.size != 2) return null
            val w = parts[0].trim().toIntOrNull() ?: return null
            val h = parts[1].trim().toIntOrNull() ?: return null
            if (w <= 0 || h <= 0) return null
            return Dimensions(w, h)
        }

        val UHD_4K = Dimensions(3840, 2160)
        val FHD = Dimensions(1920, 1080)
        val HD = Dimensions(1280, 720)
        val VERTICAL_FHD = Dimensions(1080, 1920)
        val VERTICAL_HD = Dimensions(720, 1280)
        val SQUARE_1080 = Dimensions(1080, 1080)
    }
}

fun gcd(
    a: Int,
    b: Int,
): Int {
    var x = abs(a)
    var y = abs(b)
    while (y != 0) {
        val t = x % y
        x = y
        y = t
    }
    return if (x == 0) 1 else x
}

fun gcdLong(
    a: Long,
    b: Long,
): Long {
    var x = abs(a)
    var y = abs(b)
    while (y != 0L) {
        val t = x % y
        x = y
        y = t
    }
    return if (x == 0L) 1L else x
}

/** Rational number kept reduced; used for frame rates and time bases. */
data class Rational(
    val numerator: Long,
    val denominator: Long,
) {
    init {
        require(denominator != 0L) { "zero denominator" }
    }

    val value: Double get() = numerator.toDouble() / denominator.toDouble()
    val isInteger: Boolean get() = denominator == 1L || numerator % denominator == 0L

    fun reduced(): Rational {
        if (numerator == 0L) return Rational(0, 1)
        val g = gcdLong(numerator, denominator)
        val sign = if (denominator < 0) -1L else 1L
        return Rational(sign * numerator / g, sign * denominator / g)
    }

    operator fun plus(other: Rational): Rational =
        Rational(
            numerator * other.denominator + other.numerator * denominator,
            denominator * other.denominator,
        ).reduced()

    operator fun times(other: Rational): Rational = Rational(numerator * other.numerator, denominator * other.denominator).reduced()

    operator fun div(other: Rational): Rational {
        require(other.numerator != 0L) { "division by zero rational" }
        return Rational(numerator * other.denominator, denominator * other.numerator).reduced()
    }

    /** Frame duration in milliseconds for a frame rate rational. */
    fun frameDurationMs(): Double = if (numerator == 0L) 0.0 else 1000.0 * denominator / numerator

    /** Human label such as `29.97` or `30`. */
    fun fpsLabel(): String {
        val v = value
        return if (abs(v - v.roundToLong()) < 0.001) {
            v.roundToLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", v)
        }
    }

    override fun toString(): String = "$numerator/$denominator"

    companion object {
        fun of(
            numerator: Long,
            denominator: Long,
        ): Rational = Rational(numerator, denominator).reduced()

        fun parse(raw: String): Rational? {
            val trimmed = raw.trim()
            if (trimmed.contains('/')) {
                val parts = trimmed.split('/')
                if (parts.size != 2) return null
                val n = parts[0].trim().toLongOrNull() ?: return null
                val d = parts[1].trim().toLongOrNull() ?: return null
                if (d == 0L) return null
                return of(n, d)
            }
            val asDouble = trimmed.toDoubleOrNull() ?: return null
            return fromDouble(asDouble)
        }

        /** Best rational approximation with denominator capped at 1001 (NTSC rates). */
        fun fromDouble(
            value: Double,
            maxDenominator: Long = 1001,
        ): Rational {
            if (value == 0.0) return Rational(0, 1)
            var best = Rational(value.roundToLong(), 1)
            var bestError = abs(value - best.value)
            var d = 1L
            while (d <= maxDenominator) {
                val n = (value * d).roundToLong()
                val candidate = Rational(n, d).reduced()
                val error = abs(value - candidate.value)
                if (error < bestError - 1e-12) {
                    best = candidate
                    bestError = error
                    if (error < 1e-9) break
                }
                d++
            }
            return best
        }

        val FPS_24 = of(24, 1)
        val FPS_25 = of(25, 1)
        val FPS_30 = of(30, 1)
        val FPS_50 = of(50, 1)
        val FPS_60 = of(60, 1)
        val FPS_23976 = of(24000, 1001)
        val FPS_2997 = of(30000, 1001)
        val FPS_5994 = of(60000, 1001)
    }
}

/** Byte size with human formatting and parsing. */
data class ByteSize(
    val bytes: Long,
) : Comparable<ByteSize> {
    init {
        require(bytes >= 0) { "negative size" }
    }

    val kib: Double get() = bytes / 1024.0
    val mib: Double get() = bytes / (1024.0 * 1024.0)
    val gib: Double get() = bytes / (1024.0 * 1024.0 * 1024.0)
    val kb: Double get() = bytes / 1000.0
    val mb: Double get() = bytes / 1_000_000.0
    val gb: Double get() = bytes / 1_000_000_000.0

    operator fun plus(other: ByteSize): ByteSize = ByteSize(bytes + other.bytes)

    operator fun minus(other: ByteSize): ByteSize = ByteSize(maxOf(0L, bytes - other.bytes))

    operator fun times(factor: Double): ByteSize = ByteSize((bytes * factor).roundToLong())

    operator fun times(factor: Long): ByteSize = ByteSize(bytes * factor)

    override fun compareTo(other: ByteSize): Int = bytes.compareTo(other.bytes)

    /** Binary-unit label, e.g. `1.5 GiB`. */
    fun human(): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB", "PiB")
        var value = bytes.toDouble()
        var unit = "B"
        for (u in units) {
            value /= 1024.0
            unit = u
            if (value < 1024.0) break
        }
        return String.format(java.util.Locale.US, "%.1f %s", value, unit)
    }

    /** Decimal-unit label, e.g. `1.6 GB`. */
    fun humanDecimal(): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB", "PB")
        var value = bytes.toDouble()
        var unit = "B"
        for (u in units) {
            value /= 1000.0
            unit = u
            if (value < 1000.0) break
        }
        return String.format(java.util.Locale.US, "%.1f %s", value, unit)
    }

    override fun toString(): String = human()

    companion object {
        val ZERO = ByteSize(0)

        fun kib(value: Double): ByteSize = ByteSize((value * 1024).roundToLong())

        fun mib(value: Double): ByteSize = ByteSize((value * 1024 * 1024).roundToLong())

        fun gib(value: Double): ByteSize = ByteSize((value * 1024.0.pow(3)).roundToLong())

        fun mb(value: Double): ByteSize = ByteSize((value * 1_000_000).roundToLong())

        fun gb(value: Double): ByteSize = ByteSize((value * 1_000_000_000).roundToLong())

        /** Parses `10MB`, `1.5 GiB`, `2048`, `3kb` (decimal unless `i` present). */
        fun parse(raw: String): ByteSize? {
            val match =
                Regex("^\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([a-zA-Z]{0,3})\\s*$").matchEntire(raw)
                    ?: return null
            val number = match.groupValues[1].toDoubleOrNull() ?: return null
            val unit = match.groupValues[2].lowercase()
            val multiplier: Double =
                when (unit) {
                    "", "b" -> 1.0
                    "kb" -> 1e3
                    "mb" -> 1e6
                    "gb" -> 1e9
                    "tb" -> 1e12
                    "pb" -> 1e15
                    "kib" -> 1024.0
                    "mib" -> 1024.0.pow(2)
                    "gib" -> 1024.0.pow(3)
                    "tib" -> 1024.0.pow(4)
                    "pib" -> 1024.0.pow(5)
                    "k" -> 1e3
                    "m" -> 1e6
                    "g" -> 1e9
                    "t" -> 1e12
                    else -> return null
                }
            return ByteSize((number * multiplier).roundToLong())
        }
    }
}

/** Half-open time range in milliseconds inside a timed asset. */
data class TimeRangeMs(
    val startMs: Long,
    val endMs: Long,
) {
    init {
        require(startMs >= 0) { "negative start" }
        require(endMs >= startMs) { "end before start" }
    }

    val durationMs: Long get() = endMs - startMs
    val isEmpty: Boolean get() = durationMs == 0L

    fun contains(ms: Long): Boolean = ms in startMs until endMs || (isEmpty && ms == startMs)

    fun overlaps(other: TimeRangeMs): Boolean = startMs < other.endMs && other.startMs < endMs

    fun intersection(other: TimeRangeMs): TimeRangeMs? {
        val s = maxOf(startMs, other.startMs)
        val e = minOf(endMs, other.endMs)
        return if (e > s) TimeRangeMs(s, e) else null
    }

    fun union(other: TimeRangeMs): TimeRangeMs = TimeRangeMs(minOf(startMs, other.startMs), maxOf(endMs, other.endMs))

    /** Shifts the range, preserving duration and clamping at zero. */
    fun shifted(deltaMs: Long): TimeRangeMs {
        val effective = maxOf(deltaMs, -startMs)
        return TimeRangeMs(startMs + effective, endMs + effective)
    }

    fun clampedTo(durationMs: Long): TimeRangeMs = TimeRangeMs(minOf(startMs, durationMs), minOf(endMs, durationMs))

    companion object {
        fun ofDuration(
            startMs: Long,
            durationMs: Long,
        ): TimeRangeMs = TimeRangeMs(startMs, startMs + durationMs)
    }
}

/** Formats a duration as `mm:ss.mmm` or `hh:mm:ss.mmm`. */
fun formatDurationMs(
    ms: Long,
    alwaysHours: Boolean = false,
): String {
    require(ms >= 0) { "negative duration" }
    val totalSeconds = ms / 1000
    val millis = ms % 1000
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600
    return if (hours > 0 || alwaysHours) {
        String.format(java.util.Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    } else {
        String.format(java.util.Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
    }
}

/** Parses `ss`, `mm:ss`, `hh:mm:ss` with optional fractional part. */
fun parseDurationMs(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split(':')
    if (parts.size > 3) return null
    var total = 0.0
    for ((index, part) in parts.withIndex()) {
        val value = part.toDoubleOrNull() ?: return null
        if (value < 0) return null
        if (index < parts.size - 1 && value != value.roundToLong().toDouble()) return null
        if (parts.size > 1 && index > 0 && value >= 60.0) return null
        total = total * 60 + value
    }
    return (total * 1000).roundToLong()
}

const val DAY_MS: Long = 86_400_000L
const val HOUR_MS: Long = 3_600_000L
const val MINUTE_MS: Long = 60_000L

/** Whole days between two epoch-millisecond instants (floor for positives). */
fun daysBetween(
    fromMs: Long,
    toMs: Long,
): Long = Math.floorDiv(toMs - fromMs, DAY_MS)

/** Strips diacritics and lower-cases, for search and slugs. */
fun foldAccents(text: String): String {
    val normalized = Normalizer.normalize(text, Normalizer.Form.NFD)
    val sb = StringBuilder(normalized.length)
    for (ch in normalized) {
        if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) sb.append(ch)
    }
    return sb.toString().lowercase()
}

/** URL/file safe slug: folded accents, dashes, capped length. */
fun slugify(
    text: String,
    maxLength: Int = 64,
): String {
    require(maxLength >= 1) { "maxLength must be positive" }
    val folded = foldAccents(text)
    val sb = StringBuilder()
    var lastDash = true
    for (ch in folded) {
        if (ch.isLetterOrDigit()) {
            sb.append(ch)
            lastDash = false
        } else if (!lastDash) {
            sb.append('-')
            lastDash = true
        }
        if (sb.length >= maxLength) break
    }
    var result = sb.toString().trim('-')
    if (result.length > maxLength) result = result.substring(0, maxLength).trim('-')
    return if (result.isEmpty()) "asset" else result
}

/** Normalizes a tag: folded, trimmed, inner spaces collapsed to dashes. */
fun normalizeTag(raw: String): String? {
    val folded = foldAccents(raw.trim())
    val cleaned =
        folded
            .replace(Regex("[^a-z0-9 _-]"), "")
            .trim()
            .replace(Regex("[\\s_]+"), "-")
            .trim('-')
    if (cleaned.isEmpty() || cleaned.length > 48) return null
    return cleaned
}

/** Normalizes a set of raw tags, dropping invalid ones, sorted. */
fun normalizeTags(raw: Collection<String>): Set<String> = raw.mapNotNull { normalizeTag(it) }.toSortedSet()

/** Deterministic seeded PRNG (SplitMix64) for sampling and tests. */
class SeededRandom(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += -7046029254386353131L
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    /** Uniform in `[0, bound)`. */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        val r = nextLong() ushr 1
        return (r % bound).toInt()
    }

    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun nextBoolean(probability: Double = 0.5): Boolean = nextDouble() < probability

    fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.size - 1 downTo 1) {
            val j = nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    fun <T> sample(
        items: List<T>,
        count: Int,
    ): List<T> = shuffled(items).take(count.coerceIn(0, items.size))
}

/** Exponentially weighted moving average for throughput estimates. */
class Ewma(
    private val alpha: Double,
) {
    init {
        require(alpha in 0.0..1.0) { "alpha out of range" }
    }

    var value: Double? = null
        private set
    var samples: Long = 0
        private set

    fun add(sample: Double): Double {
        val current = value
        val next = if (current == null) sample else alpha * sample + (1 - alpha) * current
        value = next
        samples++
        return next
    }

    fun reset() {
        value = null
        samples = 0
    }
}

/** Percentile over a copy of the data (nearest-rank), deterministic. */
fun percentile(
    values: List<Double>,
    p: Double,
): Double? {
    if (values.isEmpty()) return null
    require(p in 0.0..100.0) { "percentile out of range" }
    val sorted = values.sorted()
    if (p == 0.0) return sorted.first()
    val rank =
        kotlin.math
            .ceil(p / 100.0 * sorted.size)
            .toInt()
            .coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** Shannon entropy in bits per byte of a byte histogram. */
fun shannonEntropy(histogram: LongArray): Double {
    val total = histogram.sum()
    if (total == 0L) return 0.0
    var entropy = 0.0
    for (count in histogram) {
        if (count > 0) {
            val p = count.toDouble() / total
            entropy -= p * (ln(p) / ln(2.0))
        }
    }
    return entropy
}

/** Escapes text for inclusion in HTML attribution snippets. */
fun escapeHtml(text: String): String {
    val sb = StringBuilder(text.length)
    for (ch in text) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

/** Escapes text for Markdown link labels. */
fun escapeMarkdown(text: String): String =
    text
        .replace("\\", "\\\\")
        .replace("[", "\\[")
        .replace("]", "\\]")
        .replace("*", "\\*")
        .replace("_", "\\_")
        .replace("`", "\\`")
