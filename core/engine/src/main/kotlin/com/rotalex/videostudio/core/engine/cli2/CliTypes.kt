package com.rotalex.videostudio.core.engine.cli2

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

/** Process exit codes. Stable contract for scripts and CI; never renumber. */
enum class ExitCode(
    val code: Int,
    val label: String,
) {
    OK(0, "ok"),
    GENERIC(1, "error"),
    USAGE(2, "usage"),
    VALIDATION(3, "validation"),
    NOT_FOUND(4, "not-found"),
    CONFLICT(5, "conflict"),
    PERMISSION(6, "permission"),
    QUOTA(7, "quota"),
    NETWORK(8, "network"),
    RENDER(9, "render"),
    INTERNAL(10, "internal"),
    INTERRUPTED(130, "interrupted"),
    ;

    companion object {
        fun fromCode(code: Int): ExitCode = entries.firstOrNull { it.code == code } ?: GENERIC
    }
}

enum class OutputFormat {
    HUMAN,
    JSON,
    NDJSON,
    CSV,
    TSV,
    YAML,
    ;

    companion object {
        fun parse(raw: String): OutputFormat? =
            when (raw.lowercase()) {
                "human", "table", "text" -> HUMAN
                "json" -> JSON
                "ndjson", "jsonl" -> NDJSON
                "csv" -> CSV
                "tsv" -> TSV
                "yaml", "yml" -> YAML
                else -> null
            }
    }
}

enum class ColorMode {
    AUTO,
    ALWAYS,
    NEVER,
    ;

    companion object {
        fun parse(raw: String): ColorMode? = entries.firstOrNull { it.name.equals(raw, true) }
    }
}

enum class Severity { DEBUG, INFO, WARN, ERROR }

/** Structured CLI failure. [code] is the stable machine-readable identifier. */
data class CliError(
    val code: String,
    val message: String,
    val hint: String? = null,
    val exit: ExitCode = ExitCode.GENERIC,
    val details: Map<String, String> = emptyMap(),
) {
    fun toJson(): JsonValue =
        JsonValue.Obj(
            linkedMapOf<String, JsonValue>(
                "code" to JsonValue.Str(code),
                "message" to JsonValue.Str(message),
                "exit" to JsonValue.Num(exit.code.toDouble()),
            ).apply {
                hint?.let { put("hint", JsonValue.Str(it)) }
                if (details.isNotEmpty()) {
                    put(
                        "details",
                        JsonValue.Obj(
                            LinkedHashMap(details.mapValues { JsonValue.Str(it.value) }),
                        ),
                    )
                }
            },
        )
}

class CliException(
    val error: CliError,
) : RuntimeException(error.message)

fun cliFail(
    code: String,
    message: String,
    hint: String? = null,
    exit: ExitCode = ExitCode.VALIDATION,
    details: Map<String, String> = emptyMap(),
): Nothing = throw CliException(CliError(code, message, hint, exit, details))

/** Where a resolved option value came from, highest precedence first in docs. */
enum class ValueSource { CLI, ENV, CONFIG, PROFILE, DEFAULT }

data class Resolution(
    val width: Int,
    val height: Int,
) {
    val pixels: Long get() = width.toLong() * height
    val isPortrait: Boolean get() = height > width
    val isLandscape: Boolean get() = width > height
    val isSquare: Boolean get() = width == height

    /** Reduced aspect ratio, e.g. 1080x1920 -> 9:16. */
    fun aspect(): Pair<Int, Int> {
        val g = gcd(width, height)
        return (width / g) to (height / g)
    }

    fun aspectLabel(): String {
        val (a, b) = aspect()
        return "$a:$b"
    }

    fun scaled(factor: Double): Resolution =
        Resolution(
            maxOf(2, (width * factor).toInt() / 2 * 2),
            maxOf(2, (height * factor).toInt() / 2 * 2),
        )

    override fun toString(): String = "${width}x$height"

    companion object {
        val REEL = Resolution(1080, 1920)
        val SQUARE = Resolution(1080, 1080)
        val LANDSCAPE = Resolution(1920, 1080)
        val DRAFT = Resolution(540, 960)

        fun parse(raw: String): Resolution? {
            val m = Regex("""(\d{2,5})[xX:](\d{2,5})""").matchEntire(raw.trim()) ?: return null
            val w = m.groupValues[1].toInt()
            val h = m.groupValues[2].toInt()
            if (w !in 16..16384 || h !in 16..16384) return null
            return Resolution(w, h)
        }

        fun named(raw: String): Resolution? =
            when (raw.lowercase()) {
                "reel", "vertical", "9:16" -> REEL
                "square", "1:1" -> SQUARE
                "landscape", "16:9" -> LANDSCAPE
                "draft" -> DRAFT
                else -> parse(raw)
            }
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
    return maxOf(x, 1)
}

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String = "",
    val build: String = "",
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
            .let { if (it != 0) return it }
        // A release outranks any pre-release of the same core version.
        if (preRelease.isEmpty() && other.preRelease.isNotEmpty()) return 1
        if (preRelease.isNotEmpty() && other.preRelease.isEmpty()) return -1
        val a = preRelease.split('.')
        val b = other.preRelease.split('.')
        for (i in 0 until maxOf(a.size, b.size)) {
            if (i >= a.size) return -1
            if (i >= b.size) return 1
            val ai = a[i].toLongOrNull()
            val bi = b[i].toLongOrNull()
            val c =
                when {
                    ai != null && bi != null -> ai.compareTo(bi)
                    ai != null -> -1 // numeric identifiers rank below alphanumeric
                    bi != null -> 1
                    else -> a[i].compareTo(b[i])
                }
            if (c != 0) return c
        }
        return 0
    }

    fun bumpMajor() = SemVer(major + 1, 0, 0)

    fun bumpMinor() = SemVer(major, minor + 1, 0)

    fun bumpPatch() = SemVer(major, minor, patch + 1)

    override fun toString(): String =
        buildString {
            append("$major.$minor.$patch")
            if (preRelease.isNotEmpty()) append("-$preRelease")
            if (build.isNotEmpty()) append("+$build")
        }

    companion object {
        fun parse(raw: String): SemVer? {
            val m =
                Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+([0-9A-Za-z.-]+))?""")
                    .matchEntire(raw.trim()) ?: return null
            return SemVer(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4],
                m.groupValues[5],
            )
        }
    }
}

/** Deterministic SplitMix64 RNG. All CLI randomness flows through a seed. */
class SeededRng(
    seed: Long,
) {
    private var state: Long = seed

    fun nextLong(): Long {
        state += -7046029254386353131L // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        return ((nextLong() ushr 1) % bound).toInt()
    }

    fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    fun <T> pick(items: List<T>): T = items[nextInt(items.size)]

    fun <T> shuffled(items: List<T>): List<T> {
        val out = items.toMutableList()
        for (i in out.lastIndex downTo 1) {
            val j = nextInt(i + 1)
            val t = out[i]
            out[i] = out[j]
            out[j] = t
        }
        return out
    }

    /** Short deterministic id like `prj_8f3ka2`, stable for a given seed sequence. */
    fun id(
        prefix: String,
        length: Int = 6,
    ): String {
        val alphabet = "0123456789abcdefghjkmnpqrstvwxyz"
        return prefix + "_" + buildString { repeat(length) { append(alphabet[nextInt(alphabet.length)]) } }
    }
}

/** Pure validators/parsers shared by options, config and domain rules. */
object Validate {
    private val slugRe = Regex("""[a-z0-9]+(?:-[a-z0-9]+)*""")
    private val idRe = Regex("""[a-z]{2,8}_[0-9a-z]{4,32}""")
    private val hexRe = Regex("""#?[0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?""")
    private val emailRe = Regex("""[^@\s]+@[^@\s]+\.[^@\s]{2,}""")

    fun isSlug(s: String): Boolean = s.length in 1..64 && slugRe.matches(s)

    fun isId(s: String): Boolean = idRe.matches(s)

    fun isHexColor(s: String): Boolean = hexRe.matches(s.trim())

    fun normalizeHexColor(s: String): String? = if (isHexColor(s)) "#" + s.trim().removePrefix("#").uppercase() else null

    fun isEmail(s: String): Boolean = s.length <= 254 && emailRe.matches(s)

    fun isTag(s: String): Boolean = s.length in 1..32 && Regex("""[a-z0-9][a-z0-9_-]*""").matches(s)

    fun normalizeTag(s: String): String =
        s
            .trim()
            .lowercase()
            .removePrefix("#")
            .replace(Regex("""\s+"""), "-")
            .filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    /** Reject path traversal and absolute paths where a workspace-relative path is required. */
    fun isSafeRelativePath(s: String): Boolean {
        if (s.isBlank() || s.startsWith("/") || s.startsWith("\\")) return false
        if (Regex("""^[A-Za-z]:""").containsMatchIn(s)) return false
        return s.split('/', '\\').none { it == ".." || it.isEmpty() }
    }

    fun sanitizeFileName(s: String): String =
        s
            .trim()
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
            .replace(Regex("""\s+"""), "-")
            .trim('.', '-')
            .ifEmpty { "untitled" }

    /**
     * Parses `90`, `90s`, `1m30s`, `1h2m3.5s`, `01:30`, `00:01:30.250` to milliseconds.
     * A bare number is seconds. Returns null on garbage or negative input.
     */
    fun parseDurationMs(raw: String): Long? {
        val s = raw.trim().lowercase()
        if (s.isEmpty() || s.startsWith("-")) return null
        if (s.contains(':')) {
            val parts = s.split(':')
            if (parts.size !in 2..3) return null
            val nums = parts.map { it.toDoubleOrNull() ?: return null }
            if (nums.any { it < 0 }) return null
            val seconds =
                if (nums.size == 2) {
                    nums[0] * 60 + nums[1]
                } else {
                    nums[0] * 3600 + nums[1] * 60 + nums[2]
                }
            if (parts.last().toDouble() >= 60 && parts.size > 1) return null
            return (seconds * 1000).roundToLong()
        }
        Regex("""\d+(?:\.\d+)?""").matchEntire(s)?.let {
            return (s.toDouble() * 1000).roundToLong()
        }
        var rest = s
        var totalMs = 0.0
        var matched = false
        val unit = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""")
        while (rest.isNotEmpty()) {
            val m = unit.matchAt(rest, 0) ?: return null
            val v = m.groupValues[1].toDouble()
            totalMs += v *
                when (m.groupValues[2]) {
                    "h" -> 3_600_000.0
                    "m" -> 60_000.0
                    "s" -> 1_000.0
                    else -> 1.0
                }
            rest = rest.substring(m.value.length)
            matched = true
        }
        return if (matched) totalMs.roundToLong() else null
    }

    fun formatDurationMs(ms: Long): String {
        if (ms < 0) return "-" + formatDurationMs(-ms)
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        val frac = ms % 1000
        return when {
            h > 0 -> "%d:%02d:%02d".format(h, m, s)
            frac > 0 && totalSec < 60 -> "%d.%03ds".format(s, frac)
            else -> "%d:%02d".format(m, s)
        }
    }

    /** `512`, `512B`, `2KB`, `1.5MiB`, `3GB` (KB=1000, KiB=1024). */
    fun parseBytes(raw: String): Long? {
        val m =
            Regex("""(\d+(?:\.\d+)?)\s*([kmgt]i?b|b)?""", RegexOption.IGNORE_CASE)
                .matchEntire(raw.trim()) ?: return null
        val v = m.groupValues[1].toDouble()
        val unit = m.groupValues[2].lowercase()
        val mult =
            when (unit) {
                "", "b" -> 1.0
                "kb" -> 1e3
                "mb" -> 1e6
                "gb" -> 1e9
                "tb" -> 1e12
                "kib" -> 1024.0
                "mib" -> 1024.0.pow(2)
                "gib" -> 1024.0.pow(3)
                "tib" -> 1024.0.pow(4)
                else -> return null
            }
        return (v * mult).roundToLong()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "-" + formatBytes(-bytes)
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB")
        var v = bytes.toDouble()
        var u = -1
        while (v >= 1024 && u < units.lastIndex) {
            v /= 1024
            u++
        }
        return if (v >= 100) "%.0f %s".format(v, units[u]) else "%.1f %s".format(v, units[u])
    }

    fun parsePercent(raw: String): Double? {
        val s = raw.trim().removeSuffix("%")
        val v = s.toDoubleOrNull() ?: return null
        return if (v in 0.0..100.0) v else null
    }

    fun parseFps(raw: String): Double? {
        val v =
            raw
                .trim()
                .removeSuffix("fps")
                .trim()
                .toDoubleOrNull() ?: return null
        return if (v in 1.0..240.0) v else null
    }

    /** Strict yyyy-mm-dd with real calendar validation (leap years included). */
    fun isValidDate(raw: String): Boolean {
        val m = Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(raw.trim()) ?: return false
        val y = m.groupValues[1].toInt()
        val mo = m.groupValues[2].toInt()
        val d = m.groupValues[3].toInt()
        if (mo !in 1..12 || d < 1) return false
        val leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
        val days = listOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        return d <= days[mo - 1]
    }

    /** HH:MM or HH:MM:SS, 24-hour. Returns minutes since midnight. */
    fun parseTimeOfDay(raw: String): Int? {
        val m = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?""").matchEntire(raw.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        val sec = m.groupValues[3].ifEmpty { "0" }.toInt()
        if (h !in 0..23 || min !in 0..59 || sec !in 0..59) return null
        return h * 60 + min
    }

    fun formatTimeOfDay(minutes: Int): String {
        val m = ((minutes % 1440) + 1440) % 1440
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** Five-field cron subset: star, star/step, value, range, comma lists. Validates ranges. */
    fun isValidCron(raw: String): Boolean {
        val fields = raw.trim().split(Regex("""\s+"""))
        if (fields.size != 5) return false
        val ranges = listOf(0..59, 0..23, 1..31, 1..12, 0..7)
        return fields.zip(ranges).all { (field, range) ->
            field.split(',').all { part ->
                val stepParts = part.split('/')
                if (stepParts.size > 2) return@all false
                if (stepParts.size == 2 && (stepParts[1].toIntOrNull() ?: 0) < 1) return@all false
                val base = stepParts[0]
                when {
                    base == "*" -> true
                    base.contains('-') -> {
                        val ab = base.split('-')
                        ab.size == 2 &&
                            ab.all { (it.toIntOrNull() ?: -1) in range } &&
                            ab[0].toInt() <= ab[1].toInt()
                    }
                    else -> (base.toIntOrNull() ?: -1) in range
                }
            }
        }
    }

    /** Does [cron] fire at the given minute/hour/day/month/weekday (0=Sunday)? */
    fun cronMatches(
        cron: String,
        minute: Int,
        hour: Int,
        day: Int,
        month: Int,
        weekday: Int,
    ): Boolean {
        if (!isValidCron(cron)) return false
        val values = listOf(minute, hour, day, month, weekday % 7)
        val fields = cron.trim().split(Regex("""\s+"""))
        return fields.zip(values).all { (field, value) ->
            field.split(',').any { part ->
                val stepParts = part.split('/')
                val step = if (stepParts.size == 2) stepParts[1].toInt() else 1
                val base = stepParts[0]
                val inBase =
                    when {
                        base == "*" -> true
                        base.contains('-') -> {
                            val ab = base.split('-')
                            value in ab[0].toInt()..ab[1].toInt()
                        }
                        else -> base.toInt() == value || (base.toInt() == 7 && value == 0)
                    }
                if (!inBase) {
                    false
                } else {
                    val anchor =
                        when {
                            base == "*" -> 0
                            base.contains('-') -> base.split('-')[0].toInt()
                            else -> base.toInt()
                        }
                    (value - anchor) % step == 0
                }
            }
        }
    }
}

/** Text helpers: width-aware (CJK wide, combining zero), ANSI-aware. */
object TextUtil {
    private val ansiRe = Regex("""\u001B\[[0-9;]*[A-Za-z]""")

    fun stripAnsi(s: String): String = ansiRe.replace(s, "")

    fun charWidth(c: Char): Int =
        when {
            c == '\t' -> 4
            c.code < 0x20 -> 0
            c.code in 0x300..0x36F -> 0 // combining diacritics
            c.code in 0x1100..0x115F ||
                c.code in 0x2E80..0x9FFF ||
                c.code in 0xAC00..0xD7A3 ||
                c.code in 0xF900..0xFAFF ||
                c.code in 0xFE30..0xFE6F ||
                c.code in 0xFF00..0xFF60 -> 2
            else -> 1
        }

    fun displayWidth(s: String): Int = stripAnsi(s).sumOf { charWidth(it) }

    fun padEndVisible(
        s: String,
        width: Int,
    ): String {
        val w = displayWidth(s)
        return if (w >= width) s else s + " ".repeat(width - w)
    }

    fun padStartVisible(
        s: String,
        width: Int,
    ): String {
        val w = displayWidth(s)
        return if (w >= width) s else " ".repeat(width - w) + s
    }

    fun centerVisible(
        s: String,
        width: Int,
    ): String {
        val w = displayWidth(s)
        if (w >= width) return s
        val left = (width - w) / 2
        return " ".repeat(left) + s + " ".repeat(width - w - left)
    }

    /** Truncate to a display width, ending with an ellipsis when cut. */
    fun truncate(
        s: String,
        width: Int,
    ): String {
        if (width <= 0) return ""
        if (displayWidth(s) <= width) return s
        if (width == 1) return "…"
        val plain = stripAnsi(s)
        val sb = StringBuilder()
        var w = 0
        for (c in plain) {
            val cw = charWidth(c)
            if (w + cw > width - 1) break
            sb.append(c)
            w += cw
        }
        return sb.toString() + "…"
    }

    /** Word-wrap plain text; long words are hard-split. Preserves blank lines. */
    fun wrap(
        text: String,
        width: Int,
        indent: String = "",
    ): List<String> {
        require(width > indent.length + 4) { "width too small" }
        val avail = width - indent.length
        val out = mutableListOf<String>()
        for (paragraph in text.split('\n')) {
            if (paragraph.isBlank()) {
                out.add("")
                continue
            }
            var line = StringBuilder()

            fun flush() {
                if (line.isNotEmpty()) {
                    out.add(indent + line)
                    line = StringBuilder()
                }
            }
            for (word in paragraph.split(Regex("""\s+"""))) {
                var w = word
                while (displayWidth(w) > avail) {
                    flush()
                    val cut = truncate(w, avail + 1).removeSuffix("…")
                    out.add(indent + cut)
                    w = w.substring(cut.length)
                }
                when {
                    line.isEmpty() -> line.append(w)
                    displayWidth(line.toString()) + 1 + displayWidth(w) <= avail ->
                        line.append(' ').append(w)
                    else -> {
                        flush()
                        line.append(w)
                    }
                }
            }
            flush()
        }
        return out
    }

    fun levenshtein(
        a: String,
        b: String,
    ): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** Closest candidates for a typo: prefix match first, then edit distance. */
    fun suggest(
        input: String,
        candidates: Collection<String>,
        limit: Int = 3,
    ): List<String> {
        val lower = input.lowercase()
        val scored =
            candidates.map { cand ->
                val c = cand.lowercase()
                val score =
                    when {
                        c == lower -> 0
                        c.startsWith(lower) -> 1
                        lower.startsWith(c) -> 2 + (lower.length - c.length)
                        c.contains(lower) -> 2
                        else -> 2 + levenshtein(lower, c)
                    }
                cand to score
            }
        val threshold = maxOf(3, input.length / 2 + 1)
        val ranked =
            scored
                .filter { it.second <= threshold }
                .sortedWith(compareBy({ it.second }, { it.first }))
        // A clear winner (exact/prefix/one-edit) suppresses weaker matches.
        val best = ranked.firstOrNull()?.second
        val kept =
            if (best != null && best <= 3) {
                ranked.filter { it.second == best }
            } else {
                ranked
            }
        return kept.take(limit).map { it.first }
    }

    /** Subsequence fuzzy score for the command palette; null when not a subsequence. */
    fun fuzzyScore(
        query: String,
        candidate: String,
    ): Int? {
        if (query.isEmpty()) return 0
        val q = query.lowercase()
        val c = candidate.lowercase()
        var qi = 0
        var score = 0
        var streak = 0
        for (i in c.indices) {
            if (qi < q.length && c[i] == q[qi]) {
                qi++
                streak++
                score += 10 + streak * 2
                if (i == 0 || c[i - 1] in "-_ /") score += 15 // word-boundary bonus
            } else {
                streak = 0
            }
        }
        if (qi < q.length) return null
        return score - (c.length - q.length) // prefer shorter candidates
    }

    fun slugify(s: String): String {
        val folded =
            s
                .lowercase()
                .replace(Regex("""[áàäâ]"""), "a")
                .replace(Regex("""[éèëê]"""), "e")
                .replace(Regex("""[íìïî]"""), "i")
                .replace(Regex("""[óòöô]"""), "o")
                .replace(Regex("""[úùüû]"""), "u")
                .replace("ñ", "n")
        return folded
            .replace(Regex("""[^a-z0-9]+"""), "-")
            .trim('-')
            .ifEmpty { "untitled" }
    }

    fun kebabToCamel(s: String): String =
        s
            .split('-')
            .mapIndexed { i, p -> if (i == 0) p else p.replaceFirstChar { it.uppercase() } }
            .joinToString("")

    fun camelToKebab(s: String): String = s.replace(Regex("""([a-z0-9])([A-Z])"""), "$1-$2").lowercase()

    fun kebabToSnake(s: String): String = s.replace('-', '_')

    fun humanNumber(n: Long): String =
        when {
            abs(n) < 1000 -> n.toString()
            abs(n) < 1_000_000 -> trimZero(n / 1000.0) + "k"
            abs(n) < 1_000_000_000 -> trimZero(n / 1e6) + "M"
            else -> trimZero(n / 1e9) + "B"
        }

    private fun trimZero(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(v)

    fun plural(
        count: Long,
        singular: String,
        pluralForm: String = singular + "s",
    ): String = "$count " + if (count == 1L) singular else pluralForm

    /** Relative time from an injected "now"; never reads the wall clock. */
    fun relativeTime(
        epochMs: Long,
        nowMs: Long,
    ): String {
        val diff = nowMs - epochMs
        val future = diff < 0
        val absSec = abs(diff) / 1000
        val label =
            when {
                absSec < 5 -> return "just now"
                absSec < 60 -> plural(absSec, "second")
                absSec < 3600 -> plural(absSec / 60, "minute")
                absSec < 86400 -> plural(absSec / 3600, "hour")
                absSec < 86400 * 30 -> plural(absSec / 86400, "day")
                absSec < 86400 * 365 -> plural(absSec / (86400 * 30), "month")
                else -> plural(absSec / (86400 * 365), "year")
            }
        return if (future) "in $label" else "$label ago"
    }

    /** POSIX shell quoting; safe tokens pass through untouched. */
    fun shellQuote(s: String): String {
        if (s.isEmpty()) return "''"
        if (Regex("""[A-Za-z0-9_@%+=:,./-]+""").matches(s)) return s
        return "'" + s.replace("'", "'\\''") + "'"
    }

    fun shellJoin(args: List<String>): String = args.joinToString(" ") { shellQuote(it) }

    fun logScale(
        value: Double,
        max: Double,
    ): Double = if (max <= 0 || value <= 0) 0.0 else ln(1 + value) / ln(1 + max)
}
