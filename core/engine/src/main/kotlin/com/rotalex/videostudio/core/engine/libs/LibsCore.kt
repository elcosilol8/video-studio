package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Core contracts for the library-adapter layer (#96).
 *
 * Rule (Jessica, 2026-12-30): libraries first. Where a maintained
 * Kotlin/KMP library already solves a problem well, video-studio does
 * not reimplement it; it depends on it behind an interface owned here,
 * ships a deterministic fake for tests/offline rendering, and records
 * the investigation (license, maintenance, targets, size, rejected
 * alternative) in docs/numero-96.md.
 *
 * Nothing in this package imports a third-party library. The real
 * adapters live in the integrating module (Android/JVM/CMP) where the
 * dependency is declared; this package is the contract, the policy,
 * the parsers needed to validate inputs before handing them to a
 * library, and the fakes. That keeps the engine compilable standalone
 * and makes swapping a library a one-module change.
 */

// ---------------------------------------------------------------------------
// Semantic versions
// ---------------------------------------------------------------------------

/** Immutable semantic version with optional pre-release / build metadata. */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
    val build: String = "",
) : Comparable<SemVer> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) { "negative version component" }
        require(preRelease.all { it.isNotEmpty() }) { "empty pre-release identifier" }
    }

    val isStable: Boolean get() = preRelease.isEmpty()

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        // A release outranks any of its pre-releases (semver 2.0.0 §11).
        if (preRelease.isEmpty() && other.preRelease.isNotEmpty()) return 1
        if (preRelease.isNotEmpty() && other.preRelease.isEmpty()) return -1
        val n = min(preRelease.size, other.preRelease.size)
        for (i in 0 until n) {
            val a = preRelease[i]
            val b = other.preRelease[i]
            if (a == b) continue
            val ai = a.toLongOrNull()
            val bi = b.toLongOrNull()
            // Numeric identifiers compare numerically and rank below alphanumeric.
            return when {
                ai != null && bi != null -> ai.compareTo(bi)
                ai != null -> -1
                bi != null -> 1
                else -> a.compareTo(b)
            }
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    fun bumpMajor(): SemVer = SemVer(major + 1, 0, 0)

    fun bumpMinor(): SemVer = SemVer(major, minor + 1, 0)

    fun bumpPatch(): SemVer = SemVer(major, minor, patch + 1)

    /** True when [other] is in the same compatibility line (same major, or same 0.minor). */
    fun isCompatibleWith(other: SemVer): Boolean = if (major > 0) major == other.major else major == other.major && minor == other.minor

    override fun toString(): String =
        buildString {
            append(major)
                .append('.')
                .append(minor)
                .append('.')
                .append(patch)
            if (preRelease.isNotEmpty()) append('-').append(preRelease.joinToString("."))
            if (build.isNotEmpty()) append('+').append(build)
        }

    companion object {
        private val PATTERN =
            Regex(
                """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""" +
                    """(?:-((?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\.(?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?""" +
                    """(?:\+([0-9a-zA-Z-]+(?:\.[0-9a-zA-Z-]+)*))?$""",
            )

        fun parse(text: String): SemVer? {
            val m = PATTERN.matchEntire(text.trim()) ?: return null
            return SemVer(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList(),
                m.groupValues[5],
            )
        }

        fun parseOrThrow(text: String): SemVer = parse(text) ?: throw IllegalArgumentException("not a semantic version: '$text'")
    }
}

/** A version constraint as written in a Gradle version catalog / range. */
sealed interface VersionConstraint {
    fun accepts(version: SemVer): Boolean

    fun describe(): String

    data class Exact(
        val version: SemVer,
    ) : VersionConstraint {
        override fun accepts(version: SemVer): Boolean = version == this.version

        override fun describe(): String = "=$version"
    }

    data class Range(
        val lower: SemVer?,
        val lowerInclusive: Boolean,
        val upper: SemVer?,
        val upperInclusive: Boolean,
    ) : VersionConstraint {
        override fun accepts(version: SemVer): Boolean {
            if (lower != null) {
                val c = version.compareTo(lower)
                if (c < 0 || (c == 0 && !lowerInclusive)) return false
            }
            if (upper != null) {
                val c = version.compareTo(upper)
                if (c > 0 || (c == 0 && !upperInclusive)) return false
            }
            return true
        }

        override fun describe(): String {
            val lo = lower?.let { (if (lowerInclusive) "[" else "(") + it } ?: "(-inf"
            val hi = upper?.let { "$it" + (if (upperInclusive) "]" else ")") } ?: "+inf)"
            return "$lo, $hi"
        }
    }

    /** Gradle-style rich version: prefer / strictly / reject. */
    data class Rich(
        val prefer: SemVer?,
        val strictly: VersionConstraint?,
        val rejected: List<VersionConstraint> = emptyList(),
    ) : VersionConstraint {
        override fun accepts(version: SemVer): Boolean {
            if (rejected.any { it.accepts(version) }) return false
            return strictly?.accepts(version) ?: true
        }

        override fun describe(): String =
            buildString {
                prefer?.let { append("prefer ").append(it).append(' ') }
                strictly?.let { append("strictly ").append(it.describe()).append(' ') }
                if (rejected.isNotEmpty()) append("reject ").append(rejected.joinToString { it.describe() })
            }.trim()
    }

    companion object {
        /** Parses "1.2.3", "[1.2,2.0)", "(,1.5]", "1.2.+", "latest.release" is rejected. */
        fun parse(text: String): VersionConstraint? {
            val t = text.trim()
            if (t.isEmpty()) return null
            if (t.endsWith(".+")) {
                val base = t.dropLast(2).split('.').map { it.toIntOrNull() ?: return null }
                return when (base.size) {
                    1 -> Range(SemVer(base[0], 0, 0), true, SemVer(base[0] + 1, 0, 0), false)
                    2 -> Range(SemVer(base[0], base[1], 0), true, SemVer(base[0], base[1] + 1, 0), false)
                    else -> null
                }
            }
            if (t.first() == '[' || t.first() == '(') {
                val lowerIncl = t.first() == '['
                val upperIncl = t.last() == ']'
                if (t.last() != ']' && t.last() != ')') return null
                val parts = t.substring(1, t.length - 1).split(',')
                if (parts.size != 2) return null
                val lo = parts[0].trim().takeIf { it.isNotEmpty() }?.let { loose(it) ?: return null }
                val hi = parts[1].trim().takeIf { it.isNotEmpty() }?.let { loose(it) ?: return null }
                return Range(lo, lowerIncl, hi, upperIncl)
            }
            return loose(t)?.let { Exact(it) }
        }

        /** Accepts "1", "1.2" as 1.0.0 / 1.2.0 in addition to full semver. */
        fun loose(text: String): SemVer? {
            SemVer.parse(text)?.let { return it }
            val parts = text.trim().split('.')
            if (parts.size !in 1..2) return null
            val nums = parts.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
            return SemVer(nums[0], nums.getOrElse(1) { 0 }, 0)
        }
    }
}

// ---------------------------------------------------------------------------
// Licenses
// ---------------------------------------------------------------------------

enum class LicenseFamily { PERMISSIVE, WEAK_COPYLEFT, STRONG_COPYLEFT, PROPRIETARY, UNKNOWN }

data class License(
    val spdxId: String,
    val name: String,
    val family: LicenseFamily,
    val requiresAttribution: Boolean,
    val requiresNoticeFile: Boolean,
    val patentGrant: Boolean,
    val copyleftOnLinking: Boolean,
) {
    /** Can this license ship inside a closed-source distributed app/binary? */
    val shippableInClosedApp: Boolean
        get() = family == LicenseFamily.PERMISSIVE || family == LicenseFamily.WEAK_COPYLEFT

    companion object {
        val MIT = License("MIT", "MIT License", LicenseFamily.PERMISSIVE, true, false, false, false)
        val APACHE_2 = License("Apache-2.0", "Apache License 2.0", LicenseFamily.PERMISSIVE, true, true, true, false)
        val BSD_2 = License("BSD-2-Clause", "BSD 2-Clause", LicenseFamily.PERMISSIVE, true, false, false, false)
        val BSD_3 = License("BSD-3-Clause", "BSD 3-Clause", LicenseFamily.PERMISSIVE, true, false, false, false)
        val ISC = License("ISC", "ISC License", LicenseFamily.PERMISSIVE, true, false, false, false)
        val ZLIB = License("Zlib", "zlib License", LicenseFamily.PERMISSIVE, false, false, false, false)
        val MPL_2 = License("MPL-2.0", "Mozilla Public License 2.0", LicenseFamily.WEAK_COPYLEFT, true, true, true, false)
        val LGPL_2_1 = License("LGPL-2.1-only", "GNU LGPL v2.1", LicenseFamily.WEAK_COPYLEFT, true, true, true, true)
        val LGPL_3 = License("LGPL-3.0-only", "GNU LGPL v3", LicenseFamily.WEAK_COPYLEFT, true, true, true, true)
        val GPL_2 = License("GPL-2.0-only", "GNU GPL v2", LicenseFamily.STRONG_COPYLEFT, true, true, false, true)
        val GPL_3 = License("GPL-3.0-only", "GNU GPL v3", LicenseFamily.STRONG_COPYLEFT, true, true, true, true)
        val AGPL_3 = License("AGPL-3.0-only", "GNU AGPL v3", LicenseFamily.STRONG_COPYLEFT, true, true, true, true)
        val OFL_1_1 = License("OFL-1.1", "SIL Open Font License 1.1", LicenseFamily.WEAK_COPYLEFT, true, false, false, false)
        val CC0 = License("CC0-1.0", "CC0 1.0 Universal", LicenseFamily.PERMISSIVE, false, false, false, false)
        val UNKNOWN = License("LicenseRef-Unknown", "Unknown", LicenseFamily.UNKNOWN, true, true, false, true)

        private val BY_ID =
            listOf(
                MIT,
                APACHE_2,
                BSD_2,
                BSD_3,
                ISC,
                ZLIB,
                MPL_2,
                LGPL_2_1,
                LGPL_3,
                GPL_2,
                GPL_3,
                AGPL_3,
                OFL_1_1,
                CC0,
            ).associateBy { it.spdxId.lowercase() }

        fun bySpdx(id: String): License = BY_ID[id.trim().lowercase()] ?: UNKNOWN.copy(spdxId = id.trim())
    }
}

/** SPDX expression: `MIT OR Apache-2.0`, `Apache-2.0 AND (MIT OR BSD-3-Clause)`. */
sealed interface LicenseExpression {
    fun evaluate(choice: (License) -> Boolean): Boolean

    fun licenses(): Set<License>

    fun render(): String

    /** Most permissive reading: true if some OR-branch is fully shippable. */
    fun shippableInClosedApp(): Boolean = evaluate { it.shippableInClosedApp }

    data class Single(
        val license: License,
    ) : LicenseExpression {
        override fun evaluate(choice: (License) -> Boolean): Boolean = choice(license)

        override fun licenses(): Set<License> = setOf(license)

        override fun render(): String = license.spdxId
    }

    data class And(
        val left: LicenseExpression,
        val right: LicenseExpression,
    ) : LicenseExpression {
        override fun evaluate(choice: (License) -> Boolean): Boolean = left.evaluate(choice) && right.evaluate(choice)

        override fun licenses(): Set<License> = left.licenses() + right.licenses()

        override fun render(): String = "(${left.render()} AND ${right.render()})"
    }

    data class Or(
        val left: LicenseExpression,
        val right: LicenseExpression,
    ) : LicenseExpression {
        override fun evaluate(choice: (License) -> Boolean): Boolean = left.evaluate(choice) || right.evaluate(choice)

        override fun licenses(): Set<License> = left.licenses() + right.licenses()

        override fun render(): String = "(${left.render()} OR ${right.render()})"
    }

    companion object {
        fun parse(text: String): LicenseExpression {
            val tokens = tokenize(text)
            require(tokens.isNotEmpty()) { "empty license expression" }
            val parser = Parser(tokens)
            val expr = parser.parseOr()
            require(parser.atEnd()) { "trailing tokens in license expression: $text" }
            return expr
        }

        private fun tokenize(text: String): List<String> {
            val out = mutableListOf<String>()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.isWhitespace() -> i++
                    c == '(' || c == ')' -> {
                        out += c.toString()
                        i++
                    }
                    else -> {
                        var j = i
                        while (j < text.length && !text[j].isWhitespace() && text[j] != '(' && text[j] != ')') j++
                        out += text.substring(i, j)
                        i = j
                    }
                }
            }
            return out
        }

        private class Parser(
            private val tokens: List<String>,
        ) {
            private var pos = 0

            fun atEnd(): Boolean = pos >= tokens.size

            private fun peek(): String? = tokens.getOrNull(pos)

            private fun next(): String = tokens[pos++]

            fun parseOr(): LicenseExpression {
                var left = parseAnd()
                while (peek().equals("OR", ignoreCase = true)) {
                    next()
                    left = Or(left, parseAnd())
                }
                return left
            }

            private fun parseAnd(): LicenseExpression {
                var left = parseAtom()
                while (peek().equals("AND", ignoreCase = true)) {
                    next()
                    left = And(left, parseAtom())
                }
                return left
            }

            private fun parseAtom(): LicenseExpression =
                when (val t = next()) {
                    "(" -> {
                        val inner = parseOr()
                        require(next() == ")") { "unbalanced parenthesis in license expression" }
                        inner
                    }
                    else -> {
                        // WITH exception: keep the base license, note exception is dropped
                        // only for classification; render() of the base is what we audit.
                        if (peek().equals("WITH", ignoreCase = true)) {
                            next()
                            next()
                        }
                        Single(License.bySpdx(t))
                    }
                }
        }
    }
}

// ---------------------------------------------------------------------------
// Targets and library descriptors
// ---------------------------------------------------------------------------

enum class LibTarget(
    val gradleName: String,
    val isNative: Boolean,
    val isJvmFamily: Boolean,
) {
    JVM("jvm", false, true),
    ANDROID("android", false, true),
    IOS_ARM64("iosArm64", true, false),
    IOS_SIMULATOR_ARM64("iosSimulatorArm64", true, false),
    MACOS_ARM64("macosArm64", true, false),
    MACOS_X64("macosX64", true, false),
    LINUX_X64("linuxX64", true, false),
    LINUX_ARM64("linuxArm64", true, false),
    MINGW_X64("mingwX64", true, false),
    JS("js", false, false),
    WASM_JS("wasmJs", false, false),
    ANDROID_NATIVE_ARM64("androidNativeArm64", true, false),
    ;

    companion object {
        fun byGradleName(name: String): LibTarget? = entries.firstOrNull { it.gradleName == name }
    }
}

/** Targets video-studio actually ships; a library missing one needs a fallback. */
val VIDEO_STUDIO_TARGETS: Set<LibTarget> =
    setOf(
        LibTarget.JVM,
        LibTarget.ANDROID,
        LibTarget.IOS_ARM64,
        LibTarget.MACOS_ARM64,
        LibTarget.LINUX_X64,
        LibTarget.MINGW_X64,
        LibTarget.WASM_JS,
    )

enum class MaintenanceStatus { ACTIVE, SLOW, DORMANT, ARCHIVED, UNKNOWN }

enum class LibraryRole {
    LOTTIE_RENDERER,
    JS_ENGINE,
    WASM_RUNTIME,
    IMAGE_LOADER,
    IMAGE_CODEC,
    FONT_SHAPER,
    FONT_PARSER,
    AUDIO_CODEC,
    AUDIO_PLAYBACK,
    JSON,
    NETWORK,
    SERIALIZATION,
    IO,
    CONCURRENCY,
    GRAPHICS,
}

/**
 * One investigated candidate. Fields are facts recorded from the
 * investigation (see docs/numero-96.md), not marketing: [lastRelease]
 * and [investigatedOn] are ISO dates as parameters so nothing here
 * reads a wall clock.
 */
data class LibraryDescriptor(
    val id: String,
    val displayName: String,
    val role: LibraryRole,
    val group: String,
    val artifact: String,
    val version: SemVer,
    val license: LicenseExpression,
    val targets: Set<LibTarget>,
    val maintenance: MaintenanceStatus,
    val lastReleaseIso: String,
    val investigatedOnIso: String,
    val approxSizeKb: Int?,
    val nativeCode: Boolean,
    val transitiveDeps: List<String> = emptyList(),
    val repositoryUrl: String = "",
    val notes: String = "",
    val risks: List<String> = emptyList(),
) {
    init {
        require(id.isNotBlank()) { "library id blank" }
        require(approxSizeKb == null || approxSizeKb >= 0) { "negative size" }
    }

    val coordinate: String get() = "$group:$artifact:$version"
    val catalogAlias: String get() = id.replace(Regex("[^a-zA-Z0-9]+"), "-").lowercase()

    fun missingTargets(required: Set<LibTarget>): Set<LibTarget> = required - targets

    fun covers(required: Set<LibTarget>): Boolean = missingTargets(required).isEmpty()

    /** Days between last release and investigation; null when dates are malformed. */
    fun daysSinceRelease(): Int? {
        val a = isoToEpochDay(lastReleaseIso) ?: return null
        val b = isoToEpochDay(investigatedOnIso) ?: return null
        return (b - a).toInt()
    }
}

/** Howard Hinnant's days-from-civil; deterministic, no clock, no java.time. */
fun isoToEpochDay(iso: String): Long? {
    val parts = iso.trim().split('-')
    if (parts.size != 3) return null
    var y = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    val d = parts[2].toIntOrNull() ?: return null
    if (m !in 1..12 || d !in 1..31) return null
    if (m <= 2) y -= 1
    val era = if (y >= 0) y / 400 else (y - 399) / 400
    val yoe = y - era * 400
    val mp = (m + 9) % 12
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097L + doe - 719468L
}

fun epochDayToIso(epochDay: Long): String {
    val z = epochDay + 719468
    val era = if (z >= 0) z / 146097 else (z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = if (mp < 10) mp + 3 else mp - 9
    val year = if (m <= 2) y + 1 else y
    return "%04d-%02d-%02d".format(year, m, d)
}

// ---------------------------------------------------------------------------
// Selection policy: score candidates, explain the verdict
// ---------------------------------------------------------------------------

data class SelectionWeights(
    val license: Double = 3.0,
    val maintenance: Double = 3.0,
    val targetCoverage: Double = 3.0,
    val size: Double = 1.0,
    val nativeCodePenalty: Double = 1.0,
    val transitiveDeps: Double = 1.0,
    val stability: Double = 2.0,
) {
    init {
        require(listOf(license, maintenance, targetCoverage, size, nativeCodePenalty, transitiveDeps, stability).all { it >= 0.0 }) {
            "weights must be non-negative"
        }
    }
}

data class ScoredLibrary(
    val library: LibraryDescriptor,
    val score: Double,
    val reasons: List<String>,
    val blockers: List<String>,
) {
    val acceptable: Boolean get() = blockers.isEmpty()
}

object LibrarySelector {
    /**
     * Scores [candidates] for [requiredTargets]. Hard blockers (license
     * not shippable, archived, missing a required target with no
     * fallback declared) make a candidate unacceptable regardless of
     * score; the reasons list is the audit trail for the doc.
     */
    fun rank(
        candidates: List<LibraryDescriptor>,
        requiredTargets: Set<LibTarget> = VIDEO_STUDIO_TARGETS,
        weights: SelectionWeights = SelectionWeights(),
        allowMissingTargets: Set<LibTarget> = emptySet(),
        maxSizeKb: Int? = null,
    ): List<ScoredLibrary> =
        candidates
            .map { score(it, requiredTargets, weights, allowMissingTargets, maxSizeKb) }
            .sortedWith(compareByDescending<ScoredLibrary> { it.acceptable }.thenByDescending { it.score }.thenBy { it.library.id })

    fun score(
        lib: LibraryDescriptor,
        requiredTargets: Set<LibTarget> = VIDEO_STUDIO_TARGETS,
        weights: SelectionWeights = SelectionWeights(),
        allowMissingTargets: Set<LibTarget> = emptySet(),
        maxSizeKb: Int? = null,
    ): ScoredLibrary {
        val reasons = mutableListOf<String>()
        val blockers = mutableListOf<String>()
        var total = 0.0
        var weightSum = 0.0

        fun add(
            weight: Double,
            value01: Double,
            reason: String,
        ) {
            total += weight * value01.coerceIn(0.0, 1.0)
            weightSum += weight
            reasons += reason
        }

        if (!lib.license.shippableInClosedApp()) {
            blockers += "license ${lib.license.render()} is not shippable in a closed app"
            add(weights.license, 0.0, "license ${lib.license.render()}: blocker")
        } else {
            val permissive = lib.license.licenses().all { it.family == LicenseFamily.PERMISSIVE }
            add(weights.license, if (permissive) 1.0 else 0.7, "license ${lib.license.render()}: shippable")
        }

        val days = lib.daysSinceRelease()
        val maintenanceScore =
            when (lib.maintenance) {
                MaintenanceStatus.ACTIVE -> 1.0
                MaintenanceStatus.SLOW -> 0.6
                MaintenanceStatus.DORMANT -> 0.25
                MaintenanceStatus.ARCHIVED -> 0.0
                MaintenanceStatus.UNKNOWN -> 0.4
            }
        if (lib.maintenance == MaintenanceStatus.ARCHIVED) blockers += "project is archived"
        if (days != null && days > 730 && lib.maintenance != MaintenanceStatus.ACTIVE) {
            blockers += "no release in $days days (last ${lib.lastReleaseIso})"
        }
        add(
            weights.maintenance,
            maintenanceScore,
            "maintenance ${lib.maintenance}" + (days?.let { ", last release $it days before investigation" } ?: ""),
        )

        val missing = lib.missingTargets(requiredTargets)
        val hardMissing = missing - allowMissingTargets
        if (hardMissing.isNotEmpty()) {
            blockers += "missing targets ${hardMissing.joinToString { it.gradleName }}"
        }
        val coverage =
            if (requiredTargets.isEmpty()) {
                1.0
            } else {
                (requiredTargets.size - missing.size).toDouble() / requiredTargets.size
            }
        add(
            weights.targetCoverage,
            coverage,
            "targets ${lib.targets.size} declared, covers ${(coverage * 100).toInt()}% of required" +
                if (missing.isNotEmpty()) " (missing ${missing.joinToString { it.gradleName }})" else "",
        )

        val size = lib.approxSizeKb
        if (size != null && maxSizeKb != null && size > maxSizeKb) {
            blockers += "size ${size}KB exceeds budget ${maxSizeKb}KB"
        }
        add(
            weights.size,
            when {
                size == null -> 0.5
                size <= 200 -> 1.0
                size <= 1000 -> 0.8
                size <= 4000 -> 0.55
                size <= 12000 -> 0.3
                else -> 0.1
            },
            if (size == null) "size unknown" else "approx size ${size}KB",
        )

        add(
            weights.nativeCodePenalty,
            if (lib.nativeCode) 0.35 else 1.0,
            if (lib.nativeCode) "ships native code (per-ABI artifacts, page-size/ABI risk)" else "pure Kotlin/Java, no native code",
        )

        add(
            weights.transitiveDeps,
            when (lib.transitiveDeps.size) {
                0 -> 1.0
                in 1..2 -> 0.85
                in 3..5 -> 0.6
                in 6..10 -> 0.4
                else -> 0.2
            },
            "${lib.transitiveDeps.size} transitive dependencies declared",
        )

        add(
            weights.stability,
            when {
                !lib.version.isStable -> 0.3
                lib.version.major == 0 -> 0.55
                else -> 1.0
            },
            "version ${lib.version}" + if (!lib.version.isStable) " (pre-release)" else "",
        )

        val normalized = if (weightSum == 0.0) 0.0 else total / weightSum
        return ScoredLibrary(lib, normalized, reasons, blockers)
    }

    /** First acceptable candidate, or null with the blockers of the best-scoring one. */
    fun choose(
        candidates: List<LibraryDescriptor>,
        requiredTargets: Set<LibTarget> = VIDEO_STUDIO_TARGETS,
        weights: SelectionWeights = SelectionWeights(),
        allowMissingTargets: Set<LibTarget> = emptySet(),
        maxSizeKb: Int? = null,
    ): ScoredLibrary? =
        rank(candidates, requiredTargets, weights, allowMissingTargets, maxSizeKb)
            .firstOrNull { it.acceptable }
}

// ---------------------------------------------------------------------------
// Adapter lifecycle
// ---------------------------------------------------------------------------

enum class AdapterState { UNINITIALIZED, READY, DEGRADED, FAILED, CLOSED }

data class AdapterHealth(
    val adapterId: String,
    val state: AdapterState,
    val libraryCoordinate: String?,
    val detail: String = "",
    val capabilities: Set<String> = emptySet(),
) {
    val usable: Boolean get() = state == AdapterState.READY || state == AdapterState.DEGRADED
}

/** Common shape of every adapter: own interface in, library hidden behind it. */
interface LibraryAdapter {
    val adapterId: String

    fun health(): AdapterHealth

    fun close()
}

/** Result type that keeps library exceptions from leaking across the boundary. */
sealed interface LibResult<out T> {
    data class Ok<out T>(
        val value: T,
    ) : LibResult<T>

    data class Err(
        val error: LibError,
    ) : LibResult<Nothing>

    val isOk: Boolean get() = this is Ok

    fun valueOrNull(): T? = (this as? Ok)?.value

    fun errorOrNull(): LibError? = (this as? Err)?.error

    fun <R> map(f: (T) -> R): LibResult<R> =
        when (this) {
            is Ok -> Ok(f(value))
            is Err -> this
        }

    fun <R> flatMap(f: (T) -> LibResult<R>): LibResult<R> =
        when (this) {
            is Ok -> f(value)
            is Err -> this
        }

    companion object {
        fun <T> catching(block: () -> T): LibResult<T> =
            try {
                Ok(block())
            } catch (e: LibException) {
                Err(e.error)
            } catch (e: IllegalArgumentException) {
                Err(LibError.InvalidInput(e.message ?: "invalid input"))
            } catch (e: Exception) {
                Err(LibError.LibraryFailure(e::class.simpleName ?: "Exception", e.message ?: ""))
            }
    }
}

fun <T> LibResult<T>.recover(f: (LibError) -> T): T =
    when (this) {
        is LibResult.Ok -> value
        is LibResult.Err -> f(error)
    }

sealed interface LibError {
    val message: String
    val retryable: Boolean get() = false

    data class InvalidInput(
        override val message: String,
    ) : LibError

    data class Unsupported(
        override val message: String,
        val feature: String = "",
    ) : LibError

    data class ParseFailure(
        override val message: String,
        val offset: Int = -1,
    ) : LibError

    data class LibraryFailure(
        val exceptionType: String,
        override val message: String,
    ) : LibError

    data class Timeout(
        val budgetMs: Long,
        override val message: String = "exceeded ${budgetMs}ms budget",
    ) : LibError {
        override val retryable: Boolean get() = true
    }

    data class ResourceLimit(
        val resource: String,
        val limit: Long,
        val actual: Long,
    ) : LibError {
        override val message: String get() = "$resource limit $limit exceeded by $actual"
    }

    data class SandboxViolation(
        override val message: String,
        val capability: String = "",
    ) : LibError

    data class NotAvailable(
        override val message: String,
    ) : LibError {
        override val retryable: Boolean get() = true
    }

    data class Trap(
        override val message: String,
        val kind: String = "",
    ) : LibError
}

class LibException(
    val error: LibError,
) : RuntimeException(error.message)

fun libFail(error: LibError): Nothing = throw LibException(error)

// ---------------------------------------------------------------------------
// Deterministic helpers shared by adapters
// ---------------------------------------------------------------------------

object Deterministic {
    /** SplitMix64: seeded, platform-independent, no wall clock anywhere. */
    class Rng(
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

        fun nextInt(bound: Int): Int {
            require(bound > 0)
            return ((nextLong() ushr 1) % bound).toInt()
        }

        fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

        fun nextBoolean(): Boolean = nextLong() < 0

        fun <T> shuffle(list: MutableList<T>): MutableList<T> {
            for (i in list.size - 1 downTo 1) {
                val j = nextInt(i + 1)
                val tmp = list[i]
                list[i] = list[j]
                list[j] = tmp
            }
            return list
        }
    }

    /** FNV-1a 64 over bytes; stable across runs/platforms (cache keys). */
    fun fnv1a64(
        bytes: ByteArray,
        seed: Long = -3750763034362895579L,
    ): Long {
        var hash = seed
        for (b in bytes) {
            hash = hash xor (b.toLong() and 0xFF)
            hash *= 1099511628211L
        }
        return hash
    }

    fun fnv1a64(text: String): Long = fnv1a64(text.encodeToByteArray())

    fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(digits[v ushr 4]).append(digits[v and 0xF])
        }
        return sb.toString()
    }

    fun unhex(text: String): ByteArray? {
        val t = text.trim()
        if (t.length % 2 != 0) return null
        val out = ByteArray(t.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(t[i * 2], 16)
            val lo = Character.digit(t[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun base64Encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 3 <= bytes.size) {
            val n = ((bytes[i].toInt() and 0xFF) shl 16) or ((bytes[i + 1].toInt() and 0xFF) shl 8) or (bytes[i + 2].toInt() and 0xFF)
            sb
                .append(B64[(n ushr 18) and 63])
                .append(B64[(n ushr 12) and 63])
                .append(B64[(n ushr 6) and 63])
                .append(B64[n and 63])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val n = (bytes[i].toInt() and 0xFF) shl 16
                sb.append(B64[(n ushr 18) and 63]).append(B64[(n ushr 12) and 63]).append("==")
            }
            2 -> {
                val n = ((bytes[i].toInt() and 0xFF) shl 16) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
                sb
                    .append(B64[(n ushr 18) and 63])
                    .append(B64[(n ushr 12) and 63])
                    .append(B64[(n ushr 6) and 63])
                    .append('=')
            }
        }
        return sb.toString()
    }

    fun base64Decode(text: String): ByteArray? {
        val clean = text.filter { !it.isWhitespace() }
        if (clean.length % 4 != 0) return null
        val rev = IntArray(128) { -1 }
        for (i in B64.indices) rev[B64[i].code] = i
        val padding =
            when {
                clean.endsWith("==") -> 2
                clean.endsWith("=") -> 1
                else -> 0
            }
        val out = ByteArray(clean.length / 4 * 3 - padding)
        var o = 0
        var i = 0
        while (i < clean.length) {
            var n = 0
            for (k in 0 until 4) {
                val c = clean[i + k]
                val v =
                    if (c == '=') {
                        0
                    } else if (c.code < 128) {
                        rev[c.code]
                    } else {
                        -1
                    }
                if (v < 0) return null
                n = (n shl 6) or v
            }
            if (o < out.size) out[o++] = (n ushr 16).toByte()
            if (o < out.size) out[o++] = (n ushr 8).toByte()
            if (o < out.size) out[o++] = n.toByte()
            i += 4
        }
        return out
    }

    /** CRC-32 (IEEE) table-driven; used for zip/PNG chunk validation. */
    private val CRC_TABLE =
        IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) -306674912 xor (c ushr 1) else c ushr 1 }
            c
        }

    fun crc32(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ): Int {
        var crc = -1
        for (i in offset until offset + length) {
            crc = CRC_TABLE[(crc xor bytes[i].toInt()) and 0xFF] xor (crc ushr 8)
        }
        return crc xor -1
    }

    /** Pure-Kotlin SHA-256 (content addressing for caches/SBOM; no JCA dependency). */
    fun sha256(input: ByteArray): ByteArray {
        val kk =
            intArrayOf(
                0x428a2f98,
                0x71374491,
                0xb5c0fbcf.toInt(),
                0xe9b5dba5.toInt(),
                0x3956c25b,
                0x59f111f1,
                0x923f82a4.toInt(),
                0xab1c5ed5.toInt(),
                0xd807aa98.toInt(),
                0x12835b01,
                0x243185be,
                0x550c7dc3,
                0x72be5d74,
                0x80deb1fe.toInt(),
                0x9bdc06a7.toInt(),
                0xc19bf174.toInt(),
                0xe49b69c1.toInt(),
                0xefbe4786.toInt(),
                0x0fc19dc6,
                0x240ca1cc,
                0x2de92c6f,
                0x4a7484aa,
                0x5cb0a9dc,
                0x76f988da,
                0x983e5152.toInt(),
                0xa831c66d.toInt(),
                0xb00327c8.toInt(),
                0xbf597fc7.toInt(),
                0xc6e00bf3.toInt(),
                0xd5a79147.toInt(),
                0x06ca6351,
                0x14292967,
                0x27b70a85,
                0x2e1b2138,
                0x4d2c6dfc,
                0x53380d13,
                0x650a7354,
                0x766a0abb,
                0x81c2c92e.toInt(),
                0x92722c85.toInt(),
                0xa2bfe8a1.toInt(),
                0xa81a664b.toInt(),
                0xc24b8b70.toInt(),
                0xc76c51a3.toInt(),
                0xd192e819.toInt(),
                0xd6990624.toInt(),
                0xf40e3585.toInt(),
                0x106aa070,
                0x19a4c116,
                0x1e376c08,
                0x2748774c,
                0x34b0bcb5,
                0x391c0cb3,
                0x4ed8aa4a,
                0x5b9cca4f,
                0x682e6ff3,
                0x748f82ee,
                0x78a5636f,
                0x84c87814.toInt(),
                0x8cc70208.toInt(),
                0x90befffa.toInt(),
                0xa4506ceb.toInt(),
                0xbef9a3f7.toInt(),
                0xc67178f2.toInt(),
            )
        require(kk.size == 64)
        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19
        val bitLen = input.size.toLong() * 8
        val paddedSize = ((input.size + 9 + 63) / 64) * 64
        val msg = ByteArray(paddedSize)
        input.copyInto(msg)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) msg[paddedSize - 1 - i] = (bitLen ushr (8 * i)).toByte()
        val w = IntArray(64)
        var chunk = 0
        while (chunk < paddedSize) {
            for (i in 0 until 16) {
                val o = chunk + i * 4
                w[i] = ((msg[o].toInt() and 0xFF) shl 24) or ((msg[o + 1].toInt() and 0xFF) shl 16) or
                    ((msg[o + 2].toInt() and 0xFF) shl 8) or (msg[o + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = Integer.rotateRight(w[i - 15], 7) xor Integer.rotateRight(w[i - 15], 18) xor (w[i - 15] ushr 3)
                val s1 = Integer.rotateRight(w[i - 2], 17) xor Integer.rotateRight(w[i - 2], 19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = Integer.rotateRight(e, 6) xor Integer.rotateRight(e, 11) xor Integer.rotateRight(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + kk[i] + w[i]
                val s0 = Integer.rotateRight(a, 2) xor Integer.rotateRight(a, 13) xor Integer.rotateRight(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            chunk += 64
        }
        val out = ByteArray(32)
        val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        for (i in hs.indices) {
            out[i * 4] = (hs[i] ushr 24).toByte()
            out[i * 4 + 1] = (hs[i] ushr 16).toByte()
            out[i * 4 + 2] = (hs[i] ushr 8).toByte()
            out[i * 4 + 3] = hs[i].toByte()
        }
        return out
    }

    fun sha256Hex(bytes: ByteArray): String = hex(sha256(bytes))

    fun sha256Hex(text: String): String = sha256Hex(text.encodeToByteArray())

    /** Constant-time equality for hashes/signatures. */
    fun constantTimeEquals(
        a: ByteArray,
        b: ByteArray,
    ): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}

/** Byte cursor with bounds-checked reads; every parser in this package uses it. */
class ByteReader(
    val bytes: ByteArray,
    var pos: Int = 0,
) {
    val remaining: Int get() = bytes.size - pos
    val exhausted: Boolean get() = pos >= bytes.size

    fun require(
        count: Int,
        what: String = "bytes",
    ) {
        if (count < 0 || remaining < count) {
            libFail(LibError.ParseFailure("unexpected end reading $what at $pos (need $count, have $remaining)", pos))
        }
    }

    fun u8(): Int {
        require(1, "u8")
        return bytes[pos++].toInt() and 0xFF
    }

    fun i8(): Int {
        require(1, "i8")
        return bytes[pos++].toInt()
    }

    fun peekU8(): Int {
        require(1, "peek")
        return bytes[pos].toInt() and 0xFF
    }

    fun bytes(count: Int): ByteArray {
        require(count)
        val out = bytes.copyOfRange(pos, pos + count)
        pos += count
        return out
    }

    fun skip(count: Int) {
        require(count, "skip")
        pos += count
    }

    fun u16le(): Int = u8() or (u8() shl 8)

    fun u16be(): Int = (u8() shl 8) or u8()

    fun i16le(): Int = u16le().toShort().toInt()

    fun i16be(): Int = u16be().toShort().toInt()

    fun u24le(): Int = u8() or (u8() shl 8) or (u8() shl 16)

    fun u32le(): Long = u8().toLong() or (u8().toLong() shl 8) or (u8().toLong() shl 16) or (u8().toLong() shl 24)

    fun u32be(): Long = (u8().toLong() shl 24) or (u8().toLong() shl 16) or (u8().toLong() shl 8) or u8().toLong()

    fun i32le(): Int = u32le().toInt()

    fun i32be(): Int = u32be().toInt()

    fun u64le(): Long {
        var v = 0L
        for (i in 0 until 8) v = v or (u8().toLong() shl (8 * i))
        return v
    }

    fun u64be(): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or u8().toLong()
        return v
    }

    fun f32le(): Float = Float.fromBits(i32le())

    fun f64le(): Double = Double.fromBits(u64le())

    fun ascii(count: Int): String = bytes(count).decodeToString()

    fun slice(
        start: Int,
        length: Int,
    ): ByteReader {
        if (start < 0 || length < 0 || start + length > bytes.size) {
            libFail(LibError.ParseFailure("slice $start+$length out of ${bytes.size}", start))
        }
        return ByteReader(bytes.copyOfRange(start, start + length))
    }
}

class ByteWriter(
    initialCapacity: Int = 256,
) {
    private var buffer = ByteArray(max(16, initialCapacity))
    var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buffer.size) {
            var cap = buffer.size
            while (cap < size + extra) cap *= 2
            buffer = buffer.copyOf(cap)
        }
    }

    fun u8(v: Int): ByteWriter {
        ensure(1)
        buffer[size++] = v.toByte()
        return this
    }

    fun bytes(b: ByteArray): ByteWriter {
        ensure(b.size)
        b.copyInto(buffer, size)
        size += b.size
        return this
    }

    fun ascii(s: String): ByteWriter = bytes(s.encodeToByteArray())

    fun u16le(v: Int): ByteWriter = u8(v).u8(v ushr 8)

    fun u16be(v: Int): ByteWriter = u8(v ushr 8).u8(v)

    fun u32le(v: Long): ByteWriter {
        for (i in 0 until 4) u8((v ushr (8 * i)).toInt())
        return this
    }

    fun u32be(v: Long): ByteWriter {
        for (i in 3 downTo 0) u8((v ushr (8 * i)).toInt())
        return this
    }

    fun u64le(v: Long): ByteWriter {
        for (i in 0 until 8) u8((v ushr (8 * i)).toInt())
        return this
    }

    fun u64be(v: Long): ByteWriter {
        for (i in 7 downTo 0) u8((v ushr (8 * i)).toInt())
        return this
    }

    fun f32le(v: Float): ByteWriter = u32le(v.toBits().toLong() and 0xFFFFFFFFL)

    fun f64le(v: Double): ByteWriter = u64le(v.toBits())

    fun toByteArray(): ByteArray = buffer.copyOf(size)
}

/** Clamp / lerp helpers with NaN discipline (rendering must never emit NaN). */
object Numeric {
    fun clamp(
        v: Double,
        lo: Double,
        hi: Double,
    ): Double =
        when {
            v.isNaN() -> lo
            v < lo -> lo
            v > hi -> hi
            else -> v
        }

    fun clamp01(v: Double): Double = clamp(v, 0.0, 1.0)

    fun lerp(
        a: Double,
        b: Double,
        t: Double,
    ): Double = a + (b - a) * clamp01(t)

    fun inverseLerp(
        a: Double,
        b: Double,
        v: Double,
    ): Double = if (abs(b - a) < 1e-12) 0.0 else clamp01((v - a) / (b - a))

    fun nearlyEqual(
        a: Double,
        b: Double,
        eps: Double = 1e-9,
    ): Boolean = abs(a - b) <= eps

    fun wrap01(v: Double): Double {
        val r = v % 1.0
        return if (r < 0) r + 1.0 else r
    }

    fun floorDiv(
        a: Long,
        b: Long,
    ): Long {
        val q = a / b
        return if ((a xor b) < 0 && q * b != a) q - 1 else q
    }

    fun floorMod(
        a: Long,
        b: Long,
    ): Long = a - floorDiv(a, b) * b
}
