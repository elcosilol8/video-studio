package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — input hardening: path safety, archive extraction guards,
 * password policy, rate limiting, secret redaction and content sniffing.
 *
 * Everything imported (bundles, preset packs, plugins, assets) is untrusted.
 * These checks run before any of it touches disk or a renderer.
 */

/** Why a path was rejected. */
public enum class PathRejection {
    EMPTY,
    ABSOLUTE,
    TRAVERSAL,
    BACKSLASH,
    NUL_BYTE,
    RESERVED_NAME,
    TOO_LONG,
    CONTROL_CHARS,
}

/** Result of checking a relative path destined for extraction/storage. */
public data class PathCheck(
    public val safe: Boolean,
    public val normalized: String?,
    public val rejection: PathRejection?,
)

/**
 * Validates a relative path from an archive/bundle. Rejects absolute paths,
 * `..` traversal, backslashes (Windows separator smuggling), NUL/control
 * characters and reserved device names; normalizes `.` and duplicate
 * separators away.
 */
public fun checkRelativePath(
    path: String,
    maxLength: Int = 512,
): PathCheck {
    if (path.isEmpty()) return PathCheck(false, null, PathRejection.EMPTY)
    if (path.length > maxLength) return PathCheck(false, null, PathRejection.TOO_LONG)
    if (path.contains('\u0000')) return PathCheck(false, null, PathRejection.NUL_BYTE)
    if (path.any { it.code < 0x20 || it.code == 0x7F }) return PathCheck(false, null, PathRejection.CONTROL_CHARS)
    if (path.contains('\\')) return PathCheck(false, null, PathRejection.BACKSLASH)
    if (path.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(path)) {
        return PathCheck(false, null, PathRejection.ABSOLUTE)
    }
    val segments = path.split('/').filter { it.isNotEmpty() && it != "." }
    if (segments.isEmpty()) return PathCheck(false, null, PathRejection.EMPTY)
    if (segments.any { it == ".." }) return PathCheck(false, null, PathRejection.TRAVERSAL)
    val reserved =
        setOf(
            "con",
            "prn",
            "aux",
            "nul",
            "com1",
            "com2",
            "com3",
            "com4",
            "com5",
            "com6",
            "com7",
            "com8",
            "com9",
            "lpt1",
            "lpt2",
            "lpt3",
            "lpt4",
            "lpt5",
            "lpt6",
            "lpt7",
            "lpt8",
            "lpt9",
        )
    if (segments.any { it.substringBefore('.').lowercase() in reserved }) {
        return PathCheck(false, null, PathRejection.RESERVED_NAME)
    }
    if (segments.any { it.endsWith(' ') || it.endsWith('.') }) {
        return PathCheck(false, null, PathRejection.RESERVED_NAME)
    }
    return PathCheck(true, segments.joinToString("/"), null)
}

/** True when [child] stays inside [parent] after normalization (zip-slip guard). */
public fun isPathInside(
    parent: String,
    child: String,
): Boolean {
    val parentCheck = checkRelativePath(parent)
    val childCheck = checkRelativePath(child)
    if (!parentCheck.safe || !childCheck.safe) return false
    val parentNormalized = parentCheck.normalized!!
    val childNormalized = childCheck.normalized!!
    return childNormalized == parentNormalized || childNormalized.startsWith("$parentNormalized/")
}

/** Limits applied while extracting an archive. */
public data class ExtractionLimits(
    public val maxEntries: Int,
    public val maxTotalBytes: Long,
    public val maxEntryBytes: Long,
    public val maxCompressionRatio: Double,
    public val allowedExtensions: Set<String>,
) {
    init {
        platformRequire(maxEntries > 0, "extract.entries", "max entries must be positive")
        platformRequire(maxTotalBytes > 0 && maxEntryBytes > 0, "extract.bytes", "byte limits must be positive")
        platformRequire(maxCompressionRatio >= 1.0, "extract.ratio", "compression ratio limit must be >= 1")
    }
}

/** One archive entry as declared by its header, before decompression. */
public data class ArchiveEntryInfo(
    public val path: String,
    public val compressedBytes: Long,
    public val uncompressedBytes: Long,
    public val isSymlink: Boolean,
)

/** Extraction verdict: allowed entries plus every problem found. */
public data class ExtractionPlan(
    public val allowed: List<ArchiveEntryInfo>,
    public val problems: List<String>,
) {
    public val ok: Boolean get() = problems.isEmpty()
}

/**
 * Plans extraction of [entries] under [limits]: path safety, symlinks,
 * extension allowlist, per-entry/total size and zip-bomb ratio checks.
 * All-or-nothing: any problem blocks the whole archive.
 */
public fun planExtraction(
    entries: List<ArchiveEntryInfo>,
    limits: ExtractionLimits,
): ExtractionPlan {
    val problems = ArrayList<String>()
    if (entries.size > limits.maxEntries) {
        problems.add("archive has ${entries.size} entries, limit is ${limits.maxEntries}")
    }
    var totalUncompressed = 0L
    var totalCompressed = 0L
    val seenPaths = HashSet<String>()
    for (entry in entries) {
        val check = checkRelativePath(entry.path)
        if (!check.safe) {
            problems.add("unsafe path '${entry.path}': ${check.rejection}")
            continue
        }
        val normalized = check.normalized!!
        if (!seenPaths.add(normalized.lowercase())) {
            problems.add("duplicate path '$normalized' (case-insensitive)")
        }
        if (entry.isSymlink) problems.add("symlink entry '$normalized' is not allowed")
        val extension = normalized.substringAfterLast('.', "").lowercase()
        if (limits.allowedExtensions.isNotEmpty() && extension !in limits.allowedExtensions) {
            problems.add("extension '.$extension' of '$normalized' is not allowed")
        }
        if (entry.uncompressedBytes > limits.maxEntryBytes) {
            problems.add("entry '$normalized' is ${formatBytes(entry.uncompressedBytes)}, limit ${formatBytes(limits.maxEntryBytes)}")
        }
        if (entry.compressedBytes > 0) {
            val ratio = entry.uncompressedBytes.toDouble() / entry.compressedBytes.toDouble()
            if (ratio > limits.maxCompressionRatio) {
                problems.add("entry '$normalized' compression ratio ${ratio.toInt()}x exceeds ${limits.maxCompressionRatio}x (zip bomb?)")
            }
        }
        totalUncompressed += entry.uncompressedBytes
        totalCompressed += entry.compressedBytes
    }
    if (totalUncompressed > limits.maxTotalBytes) {
        problems.add("archive expands to ${formatBytes(totalUncompressed)}, limit ${formatBytes(limits.maxTotalBytes)}")
    }
    if (totalCompressed > 0 && totalUncompressed.toDouble() / totalCompressed.toDouble() > limits.maxCompressionRatio) {
        problems.add("overall compression ratio exceeds ${limits.maxCompressionRatio}x (zip bomb?)")
    }
    return ExtractionPlan(if (problems.isEmpty()) entries else emptyList(), problems)
}

/** Password policy evaluation with actionable failures. */
public data class PasswordAssessment(
    public val acceptable: Boolean,
    public val score: Int,
    public val failures: List<String>,
    public val suggestions: List<String>,
)

/** Configurable password policy; defaults follow current NIST guidance. */
public data class PasswordPolicy(
    public val minLength: Int = 12,
    public val maxLength: Int = 256,
    public val requireMixedCase: Boolean = false,
    public val requireDigit: Boolean = false,
    public val requireSymbol: Boolean = false,
    public val blockCommonPasswords: Boolean = true,
    public val forbidUserInfo: Boolean = true,
) {
    init {
        platformRequire(minLength in 8..128, "password.min", "min length out of range")
        platformRequire(maxLength >= minLength, "password.max", "max length below min length")
    }
}

/**
 * Assesses [password] against [policy]. Length and blocklist dominate the
 * score, per NIST SP 800-63B: composition rules are optional and off by
 * default. [userInfo] fragments (name, email local part) must not appear.
 */
public fun assessPassword(
    password: String,
    policy: PasswordPolicy = PasswordPolicy(),
    userInfo: List<String> = emptyList(),
): PasswordAssessment {
    val failures = ArrayList<String>()
    val suggestions = ArrayList<String>()
    if (password.length < policy.minLength) {
        failures.add("at least ${policy.minLength} characters required")
        suggestions.add("use a longer passphrase")
    }
    if (password.length > policy.maxLength) failures.add("at most ${policy.maxLength} characters allowed")
    if (policy.requireMixedCase && !(password.any { it.isLowerCase() } && password.any { it.isUpperCase() })) {
        failures.add("mix upper and lower case")
    }
    if (policy.requireDigit && password.none { it.isDigit() }) failures.add("include a digit")
    if (policy.requireSymbol && password.all { it.isLetterOrDigit() }) failures.add("include a symbol")
    if (policy.blockCommonPasswords && password.lowercase() in CommonPasswords.set) {
        failures.add("this password is on the common-password blocklist")
        suggestions.add("choose something unique to this account")
    }
    if (policy.forbidUserInfo) {
        val lowered = password.lowercase()
        for (fragment in userInfo) {
            val cleaned = fragment.lowercase().trim()
            if (cleaned.length >= 3 && cleaned in lowered) {
                failures.add("password must not contain your name or email")
                break
            }
        }
    }
    if (password.toSet().size <= 3 && password.isNotEmpty()) {
        failures.add("too few distinct characters")
    }
    if (Regex("(.)\\1{3,}").containsMatchIn(password)) {
        suggestions.add("avoid repeating the same character")
    }
    val sequences = listOf("abcd", "1234", "qwerty", "asdf", "zxcv", "0123", "9876")
    if (sequences.any { it in password.lowercase() }) {
        suggestions.add("avoid keyboard/alphabet sequences")
    }
    var score = 0
    score += minOf(40, password.length * 2)
    score += password.toSet().size.coerceAtMost(20)
    if (password.any { it.isUpperCase() } && password.any { it.isLowerCase() }) score += 10
    if (password.any { it.isDigit() }) score += 10
    if (password.any { !it.isLetterOrDigit() }) score += 10
    if (password.length >= 20) score += 10
    if (failures.isNotEmpty()) score = minOf(score, 39)
    return PasswordAssessment(failures.isEmpty(), score.coerceIn(0, 100), failures, suggestions)
}

/** Token-bucket rate limiter with injected time. */
public class RateLimiter(
    public val capacity: Int,
    public val refillPerSecond: Double,
) {
    init {
        platformRequire(capacity > 0, "rate.capacity", "capacity must be positive")
        platformRequire(refillPerSecond > 0, "rate.refill", "refill must be positive")
    }

    private class Bucket(
        var tokens: Double,
        var lastRefillMs: Long,
    )

    private val buckets = HashMap<String, Bucket>()

    private fun bucketFor(
        key: String,
        nowMs: Long,
    ): Bucket {
        val bucket = buckets.getOrPut(key) { Bucket(capacity.toDouble(), nowMs) }
        val elapsedSeconds = maxOf(0L, nowMs - bucket.lastRefillMs) / 1000.0
        bucket.tokens = minOf(capacity.toDouble(), bucket.tokens + elapsedSeconds * refillPerSecond)
        bucket.lastRefillMs = nowMs
        return bucket
    }

    /** Consumes [cost] tokens for [key]; false when the bucket is empty. */
    public fun tryAcquire(
        key: String,
        nowMs: Long,
        cost: Int = 1,
    ): Boolean {
        platformRequire(cost > 0, "rate.cost", "cost must be positive")
        val bucket = bucketFor(key, nowMs)
        if (bucket.tokens < cost) return false
        bucket.tokens -= cost
        return true
    }

    /** Milliseconds until [cost] tokens will be available for [key]. */
    public fun retryAfterMs(
        key: String,
        nowMs: Long,
        cost: Int = 1,
    ): Long {
        val bucket = bucketFor(key, nowMs)
        if (bucket.tokens >= cost) return 0L
        val deficit = cost - bucket.tokens
        return kotlin.math.ceil(deficit / refillPerSecond * 1000.0).toLong()
    }

    public fun remaining(
        key: String,
        nowMs: Long,
    ): Double = bucketFor(key, nowMs).tokens

    public fun reset(key: String) {
        buckets.remove(key)
    }

    public fun trackedKeys(): Int = buckets.size

    /** Drops buckets idle since before [cutoffMs] to bound memory. */
    public fun pruneIdle(cutoffMs: Long): Int {
        val before = buckets.size
        buckets.entries.removeAll { it.value.lastRefillMs < cutoffMs }
        return before - buckets.size
    }
}

/** Login throttling: exponential backoff after repeated failures. */
public class LoginThrottle(
    public val freeAttempts: Int = 3,
    public val baseDelayMs: Long = 1000L,
    public val maxDelayMs: Long = 15 * 60 * 1000L,
) {
    init {
        platformRequire(freeAttempts >= 0, "throttle.free", "free attempts must not be negative")
        platformRequire(baseDelayMs > 0 && maxDelayMs >= baseDelayMs, "throttle.delay", "bad delay bounds")
    }

    private class State(
        var failures: Int,
        var lockedUntilMs: Long,
    )

    private val states = HashMap<String, State>()

    /** Delay that would apply after [failures] consecutive failures. */
    public fun delayForFailures(failures: Int): Long {
        if (failures <= freeAttempts) return 0L
        val exponent = minOf(failures - freeAttempts - 1, 30)
        val delay = baseDelayMs * (1L shl minOf(exponent, 20))
        return minOf(delay, maxDelayMs)
    }

    public fun recordFailure(
        key: String,
        nowMs: Long,
    ): Long {
        val state = states.getOrPut(key) { State(0, 0L) }
        state.failures++
        val delay = delayForFailures(state.failures)
        state.lockedUntilMs = nowMs + delay
        return delay
    }

    public fun recordSuccess(key: String) {
        states.remove(key)
    }

    /** Milliseconds the caller must still wait, 0 when an attempt is allowed. */
    public fun waitMs(
        key: String,
        nowMs: Long,
    ): Long {
        val state = states[key] ?: return 0L
        return maxOf(0L, state.lockedUntilMs - nowMs)
    }

    public fun failures(key: String): Int = states[key]?.failures ?: 0
}

/** Redacts secret-looking values from text before logging/sharing. */
public fun redactSecrets(text: String): String {
    var result = text
    val patterns =
        listOf(
            Regex("(?i)(password|passwd|secret|token|api[_-]?key|authorization)\\s*[:=]\\s*\\S+"),
            Regex("(?i)bearer\\s+[A-Za-z0-9._\\-]+"),
            Regex("\\bv1\\.[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\b"),
            Regex("\\b[A-Za-z0-9_\\-]{32,}\\.[A-Za-z0-9_\\-]{16,}\\b"),
        )
    for (pattern in patterns) {
        result =
            pattern.replace(result) { match ->
                val value = match.value
                val separator = value.indexOfFirst { it == ':' || it == '=' }
                if (separator >= 0) value.substring(0, separator + 1) + "[redacted]" else "[redacted]"
            }
    }
    return result
}

/** Masks all but the last [visibleTail] characters of an identifier. */
public fun maskIdentifier(
    value: String,
    visibleTail: Int = 4,
): String {
    platformRequire(visibleTail >= 0, "mask.tail", "visible tail must not be negative")
    if (value.length <= visibleTail) return "*".repeat(value.length)
    return "*".repeat(value.length - visibleTail) + value.takeLast(visibleTail)
}

/** Detected content type from magic bytes; extension is never trusted. */
public data class SniffedType(
    public val id: String,
    public val mimeType: String,
    public val category: String,
)

/** Sniffs [header] bytes against the magic-number table. */
public fun sniffContentType(header: ByteArray): SniffedType? {
    // RIFF container: the form type at offset 8 decides WebP vs WAV.
    if (header.size >= 12 && header.copyOfRange(0, 4).decodeToString() == "RIFF") {
        return when (header.copyOfRange(8, 12).decodeToString()) {
            "WEBP" -> SniffedType("webp", "image/webp", "image")
            "WAVE" -> SniffedType("wav", "audio/wav", "audio")
            else -> SniffedType("riff", "application/octet-stream", "data")
        }
    }
    for (signature in ContentSignatures.all) {
        val magic = hexToBytes(signature.magicHex)
        if (header.size < signature.offset + magic.size) continue
        var matches = true
        for (i in magic.indices) {
            if (header[signature.offset + i] != magic[i]) {
                matches = false
                break
            }
        }
        if (matches) return SniffedType(signature.id, signature.mimeType, signature.category)
    }
    val text = header.take(512).toByteArray().decodeToString()
    val trimmed = text.trimStart()
    return when {
        trimmed.startsWith("{") || trimmed.startsWith("[") -> SniffedType("json", "application/json", "data")
        trimmed.startsWith("<svg") || trimmed.startsWith("<?xml") -> SniffedType("xml", "application/xml", "data")
        header.isNotEmpty() && header.all { it.toInt() in 9..13 || it.toInt() in 32..126 } ->
            SniffedType("text", "text/plain", "data")
        else -> null
    }
}

/** True when the sniffed type contradicts the claimed file extension. */
public fun extensionMismatch(
    fileName: String,
    header: ByteArray,
): Boolean {
    val sniffed = sniffContentType(header) ?: return false
    val extension = fileName.substringAfterLast('.', "").lowercase()
    if (extension.isEmpty()) return false
    val expected = ContentSignatures.extensionsFor(sniffed.id)
    return expected.isNotEmpty() && extension !in expected
}

/** Common-password blocklist sample; production wiring loads a full list. */
public object CommonPasswords {
    public val set: Set<String> =
        setOf(
            "password",
            "123456",
            "123456789",
            "qwerty",
            "password1",
            "12345",
            "12345678",
            "qwerty123",
            "111111",
            "123123",
            "abc123",
            "1234567",
            "password123",
            "iloveyou",
            "1q2w3e4r",
            "000000",
            "qwertyuiop",
            "football",
            "monkey",
            "dragon",
            "master",
            "sunshine",
            "princess",
            "letmein",
            "shadow",
            "superman",
            "michael",
            "ninja",
            "mustang",
            "password1234",
            "admin",
            "welcome",
            "login",
            "starwars",
            "whatever",
            "freedom",
            "trustno1",
            "baseball",
            "charlie",
            "thomas",
            "jordan",
            "hunter",
            "ranger",
            "buster",
            "soccer",
            "hockey",
            "killer",
            "george",
            "crazy",
            "pepper",
            "ginger",
            "marlboro",
            "diamond",
            "golden",
            "silver",
            "copper",
            "bronze",
            "ironman",
            "batman",
            "spiderman",
            "computer",
            "michelle",
            "jessica",
            "andrew",
            "joshua",
            "daniel",
            "matthew",
            "robert",
            "johnny",
            "pepper1111",
            "qwerty1",
            "123qwe",
            "zxcvbnm",
            "asdfgh",
            "qazwsx",
            "123321",
            "654321",
            "7777777",
            "555555",
            "88888888",
            "passw0rd",
            "p@ssw0rd",
            "changeme",
            "secret123",
            "video123",
            "studio123",
            "render123",
            "hazloahora",
            "argentina",
            "buenosaires",
            "futbol123",
            "river123",
            "boca123",
        )
}

/** One magic-number signature. */
public data class ContentSignature(
    public val id: String,
    public val mimeType: String,
    public val category: String,
    public val offset: Int,
    public val magicHex: String,
    public val extensions: Set<String>,
)

/** Magic-number table for content sniffing. */
public object ContentSignatures {
    public val all: List<ContentSignature> =
        listOf(
            ContentSignature(
                id = "png",
                mimeType = "image/png",
                category = "image",
                offset = 0,
                magicHex = "89504e470d0a1a0a",
                extensions = setOf("png"),
            ),
            ContentSignature(
                id = "jpeg",
                mimeType = "image/jpeg",
                category = "image",
                offset = 0,
                magicHex = "ffd8ff",
                extensions = setOf("jpg", "jpeg"),
            ),
            ContentSignature(
                id = "gif",
                mimeType = "image/gif",
                category = "image",
                offset = 0,
                magicHex = "47494638",
                extensions = setOf("gif"),
            ),
            ContentSignature(
                id = "webp",
                mimeType = "image/webp",
                category = "image",
                offset = 0,
                magicHex = "52494646",
                extensions = setOf("webp"),
            ),
            ContentSignature(
                id = "bmp",
                mimeType = "image/bmp",
                category = "image",
                offset = 0,
                magicHex = "424d",
                extensions = setOf("bmp"),
            ),
            ContentSignature(
                id = "mp4",
                mimeType = "video/mp4",
                category = "video",
                offset = 4,
                magicHex = "66747970",
                extensions = setOf("mp4", "m4v", "mov"),
            ),
            ContentSignature(
                id = "webm",
                mimeType = "video/webm",
                category = "video",
                offset = 0,
                magicHex = "1a45dfa3",
                extensions = setOf("webm", "mkv"),
            ),
            ContentSignature(
                id = "mp3",
                mimeType = "audio/mpeg",
                category = "audio",
                offset = 0,
                magicHex = "494433",
                extensions = setOf("mp3"),
            ),
            ContentSignature(
                id = "wav",
                mimeType = "audio/wav",
                category = "audio",
                offset = 0,
                magicHex = "52494646",
                extensions = setOf("wav"),
            ),
            ContentSignature(
                id = "ogg",
                mimeType = "audio/ogg",
                category = "audio",
                offset = 0,
                magicHex = "4f676753",
                extensions = setOf("ogg", "opus"),
            ),
            ContentSignature(
                id = "flac",
                mimeType = "audio/flac",
                category = "audio",
                offset = 0,
                magicHex = "664c6143",
                extensions = setOf("flac"),
            ),
            ContentSignature(
                id = "zip",
                mimeType = "application/zip",
                category = "archive",
                offset = 0,
                magicHex = "504b0304",
                extensions = setOf("zip", "jar", "apk"),
            ),
            ContentSignature(
                id = "gzip",
                mimeType = "application/gzip",
                category = "archive",
                offset = 0,
                magicHex = "1f8b",
                extensions = setOf("gz", "tgz"),
            ),
            ContentSignature(
                id = "pdf",
                mimeType = "application/pdf",
                category = "document",
                offset = 0,
                magicHex = "25504446",
                extensions = setOf("pdf"),
            ),
            ContentSignature(
                id = "wasm",
                mimeType = "application/wasm",
                category = "code",
                offset = 0,
                magicHex = "0061736d",
                extensions = setOf("wasm"),
            ),
            ContentSignature(
                id = "elf",
                mimeType = "application/x-elf",
                category = "code",
                offset = 0,
                magicHex = "7f454c46",
                extensions = setOf("so"),
            ),
            ContentSignature(
                id = "sqlite",
                mimeType = "application/vnd.sqlite3",
                category = "data",
                offset = 0,
                magicHex = "53514c69746520666f726d6174203300",
                extensions = setOf("db", "sqlite"),
            ),
        )

    public fun extensionsFor(id: String): Set<String> = all.firstOrNull { it.id == id }?.extensions ?: emptySet()

    public fun byCategory(category: String): List<ContentSignature> = all.filter { it.category == category }
}
