package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — application updates: semantic versions, signed manifests,
 * staged rollout, channel policy and rollback eligibility.
 *
 * The decision "should this install update now?" is a pure function of the
 * current version, the manifest, the install id and the time, so it can be
 * tested exhaustively and reproduced from a support report. Rollout uses
 * [bucketOf]: raising the percentage only ever adds installs, never removes
 * one that already qualified.
 */

/** Semantic version with optional prerelease and build metadata. */
public data class SemVer(
    public val major: Int,
    public val minor: Int,
    public val patch: Int,
    public val prerelease: String = "",
    public val build: String = "",
) : Comparable<SemVer> {
    init {
        platformRequire(major >= 0 && minor >= 0 && patch >= 0, "semver.negative", "version parts must not be negative")
        platformRequire(
            prerelease.all { it.isLetterOrDigit() || it == '-' || it == '.' },
            "semver.prerelease",
            "bad prerelease '$prerelease'",
        )
        platformRequire(build.all { it.isLetterOrDigit() || it == '-' || it == '.' }, "semver.build", "bad build metadata '$build'")
    }

    public val isPrerelease: Boolean get() = prerelease.isNotEmpty()

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1
        val mine = prerelease.split('.')
        val theirs = other.prerelease.split('.')
        for (i in 0 until minOf(mine.size, theirs.size)) {
            val a = mine[i]
            val b = theirs[i]
            val aNumber = a.toLongOrNull()
            val bNumber = b.toLongOrNull()
            val comparison =
                when {
                    aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
                    aNumber != null -> -1
                    bNumber != null -> 1
                    else -> a.compareTo(b)
                }
            if (comparison != 0) return comparison
        }
        return mine.size.compareTo(theirs.size)
    }

    override fun toString(): String {
        val base = "$major.$minor.$patch"
        val withPre = if (prerelease.isEmpty()) base else "$base-$prerelease"
        return if (build.isEmpty()) withPre else "$withPre+$build"
    }

    public fun bumpMajor(): SemVer = SemVer(major + 1, 0, 0)

    public fun bumpMinor(): SemVer = SemVer(major, minor + 1, 0)

    public fun bumpPatch(): SemVer = SemVer(major, minor, patch + 1)

    public fun release(): SemVer = SemVer(major, minor, patch)

    /** True when [other] is in the same major line (compatible upgrade). */
    public fun sameMajorAs(other: SemVer): Boolean = major == other.major

    public companion object {
        /** Parses `1.2.3`, `v1.2.3-beta.1`, `1.2.3+build.5`; rejects partial versions. */
        public fun parse(text: String): SemVer {
            val trimmed = text.trim().removePrefix("v").removePrefix("V")
            val buildParts = trimmed.split('+', limit = 2)
            val build = if (buildParts.size == 2) buildParts[1] else ""
            val preParts = buildParts[0].split('-', limit = 2)
            val prerelease = if (preParts.size == 2) preParts[1] else ""
            val numbers = preParts[0].split('.')
            platformRequire(numbers.size == 3, "semver.format", "expected major.minor.patch in '$text'")
            val parsed =
                numbers.map { part ->
                    platformRequire(part.isNotEmpty() && part.all { it.isDigit() }, "semver.format", "non-numeric version part '$part'")
                    platformRequire(part.length == 1 || !part.startsWith("0"), "semver.leading_zero", "leading zero in '$part'")
                    part.toIntOrNull() ?: throw PlatformException("semver.format", "version part '$part' too large")
                }
            return SemVer(parsed[0], parsed[1], parsed[2], prerelease, build)
        }

        public fun parseOrNull(text: String): SemVer? =
            try {
                parse(text)
            } catch (failure: PlatformException) {
                null
            }
    }
}

/** A version range like `>=1.2.0 <2.0.0`, `^1.2.3`, `~1.2.3`, `1.2.x`, `*`. */
public data class VersionRange(
    public val expression: String,
) {
    init {
        platformRequire(expression.isNotBlank(), "range.empty", "version range must not be blank")
    }

    public fun contains(version: SemVer): Boolean {
        val trimmed = expression.trim()
        if (trimmed == "*" || trimmed.equals("x", ignoreCase = true)) return true
        if (trimmed.startsWith("^")) {
            val base = SemVer.parse(trimmed.drop(1))
            val upper = if (base.major > 0) SemVer(base.major + 1, 0, 0) else SemVer(0, base.minor + 1, 0)
            return version >= base && version < upper
        }
        if (trimmed.startsWith("~")) {
            val base = SemVer.parse(trimmed.drop(1))
            return version >= base && version < SemVer(base.major, base.minor + 1, 0)
        }
        if (trimmed.endsWith(".x") || trimmed.endsWith(".*")) {
            val prefix = trimmed.dropLast(2).split('.')
            return when (prefix.size) {
                1 -> version.major == prefix[0].toIntOrNull()
                2 -> version.major == prefix[0].toIntOrNull() && version.minor == prefix[1].toIntOrNull()
                else -> false
            }
        }
        return trimmed.split(' ', ',').filter { it.isNotBlank() }.all { comparator ->
            when {
                comparator.startsWith(">=") -> version >= SemVer.parse(comparator.drop(2))
                comparator.startsWith("<=") -> version <= SemVer.parse(comparator.drop(2))
                comparator.startsWith(">") -> version > SemVer.parse(comparator.drop(1))
                comparator.startsWith("<") -> version < SemVer.parse(comparator.drop(1))
                comparator.startsWith("=") -> version == SemVer.parse(comparator.drop(1))
                else -> version == SemVer.parse(comparator)
            }
        }
    }
}

/** Update channel; more stable channels receive releases later. */
public enum class UpdateChannel { NIGHTLY, BETA, STABLE, LTS }

/** One downloadable artifact for a platform/architecture. */
public data class UpdateArtifact(
    public val platform: String,
    public val architecture: String,
    public val url: String,
    public val sizeBytes: Long,
    public val sha256Hex: String,
) {
    init {
        platformRequire(url.startsWith("https://"), "update.url", "artifact URL must be https")
        platformRequire(sizeBytes > 0, "update.size", "artifact size must be positive")
        platformRequire(sha256Hex.length == 64, "update.hash", "artifact hash must be sha256 hex")
    }
}

/**
 * Signed update manifest. The signature is HMAC-SHA256 in this standalone
 * package; production wiring should use Ed25519 (see CryptoAlgorithms) with
 * the same canonical payload, so the verification shape does not change.
 */
public data class UpdateManifest(
    public val version: SemVer,
    public val channel: UpdateChannel,
    public val releasedAtMs: Long,
    public val rolloutPercent: Double,
    public val minSupportedVersion: SemVer,
    public val schemaVersion: Int,
    public val requiresRestart: Boolean,
    public val mandatory: Boolean,
    public val artifacts: List<UpdateArtifact>,
    public val releaseNotes: String,
    public val signatureHex: String,
) {
    init {
        platformRequire(rolloutPercent in 0.0..100.0, "update.rollout", "rollout must be 0..100")
        platformRequire(artifacts.isNotEmpty(), "update.artifacts", "manifest needs at least one artifact")
    }

    public fun canonicalBytes(): ByteArray =
        canonicalFields(
            version.toString(),
            channel.name,
            releasedAtMs.toString(),
            rolloutPercent.toString(),
            minSupportedVersion.toString(),
            schemaVersion.toString(),
            requiresRestart.toString(),
            mandatory.toString(),
            artifacts
                .sortedWith(compareBy({ it.platform }, { it.architecture }))
                .joinToString(";") { "${it.platform}/${it.architecture}:${it.sha256Hex}:${it.sizeBytes}" },
            releaseNotes,
        )

    public fun sign(signingKey: ByteArray): UpdateManifest = copy(signatureHex = hmacSha256(signingKey, canonicalBytes()).toHex())

    public fun signatureValid(signingKey: ByteArray): Boolean =
        signatureHex.isNotEmpty() &&
            constantTimeEquals(hmacSha256(signingKey, canonicalBytes()).toHex(), signatureHex.lowercase())

    public fun artifactFor(
        platform: String,
        architecture: String,
    ): UpdateArtifact? =
        artifacts.firstOrNull { it.platform == platform && it.architecture == architecture }
            ?: artifacts.firstOrNull { it.platform == platform && it.architecture == "universal" }
}

/** Why an install is or is not offered an update. */
public enum class UpdateDecisionKind {
    UPDATE_AVAILABLE,
    MANDATORY_UPDATE,
    UP_TO_DATE,
    NOT_IN_ROLLOUT,
    WRONG_CHANNEL,
    PRERELEASE_NOT_ALLOWED,
    SIGNATURE_INVALID,
    NO_ARTIFACT_FOR_PLATFORM,
    DOWNGRADE_REFUSED,
}

/** Update decision with the artifact to download when applicable. */
public data class UpdateDecision(
    public val kind: UpdateDecisionKind,
    public val currentVersion: SemVer,
    public val candidateVersion: SemVer?,
    public val artifact: UpdateArtifact?,
    public val reason: String,
) {
    public val shouldUpdate: Boolean
        get() = kind == UpdateDecisionKind.UPDATE_AVAILABLE || kind == UpdateDecisionKind.MANDATORY_UPDATE
}

/** Install-side update preferences. */
public data class UpdatePreferences(
    public val channel: UpdateChannel,
    public val allowPrerelease: Boolean,
    public val autoDownload: Boolean,
    public val autoInstall: Boolean,
    public val meteredConnection: Boolean,
)

/**
 * Decides whether [installId] on [currentVersion] should take [manifest].
 * Channel order: an install only sees manifests from its channel or a more
 * stable one, unless it explicitly opted into prereleases.
 */
public fun decideUpdate(
    currentVersion: SemVer,
    manifest: UpdateManifest,
    installId: String,
    platform: String,
    architecture: String,
    preferences: UpdatePreferences,
    signingKey: ByteArray,
): UpdateDecision {
    fun decision(
        kind: UpdateDecisionKind,
        reason: String,
        artifact: UpdateArtifact? = null,
    ) = UpdateDecision(kind, currentVersion, manifest.version, artifact, reason)
    if (!manifest.signatureValid(signingKey)) {
        return decision(UpdateDecisionKind.SIGNATURE_INVALID, "manifest signature does not verify")
    }
    if (manifest.version <= currentVersion) {
        return if (manifest.version < currentVersion) {
            decision(UpdateDecisionKind.DOWNGRADE_REFUSED, "manifest ${manifest.version} is older than installed $currentVersion")
        } else {
            decision(UpdateDecisionKind.UP_TO_DATE, "already on ${manifest.version}")
        }
    }
    val channelRank =
        mapOf(
            UpdateChannel.NIGHTLY to 0,
            UpdateChannel.BETA to 1,
            UpdateChannel.STABLE to 2,
            UpdateChannel.LTS to 3,
        )
    if (channelRank.getValue(manifest.channel) < channelRank.getValue(preferences.channel)) {
        return decision(UpdateDecisionKind.WRONG_CHANNEL, "manifest is ${manifest.channel}, install follows ${preferences.channel}")
    }
    if (manifest.version.isPrerelease && !preferences.allowPrerelease) {
        return decision(UpdateDecisionKind.PRERELEASE_NOT_ALLOWED, "${manifest.version} is a prerelease")
    }
    val artifact =
        manifest.artifactFor(platform, architecture)
            ?: return decision(UpdateDecisionKind.NO_ARTIFACT_FOR_PLATFORM, "no artifact for $platform/$architecture")
    val bucket = bucketOf(installId, "update-${manifest.version}")
    val threshold = (manifest.rolloutPercent * 100).toInt()
    val inRollout = bucket < threshold
    val forced = manifest.mandatory || currentVersion < manifest.minSupportedVersion
    if (!inRollout && !forced) {
        return decision(UpdateDecisionKind.NOT_IN_ROLLOUT, "install bucket $bucket outside ${manifest.rolloutPercent}% rollout")
    }
    return if (forced) {
        decision(UpdateDecisionKind.MANDATORY_UPDATE, "mandatory update to ${manifest.version}", artifact)
    } else {
        decision(UpdateDecisionKind.UPDATE_AVAILABLE, "update to ${manifest.version} available", artifact)
    }
}

/** Whether downloading now respects connection/metering preferences. */
public fun shouldAutoDownload(
    decision: UpdateDecision,
    preferences: UpdatePreferences,
): Boolean {
    if (!decision.shouldUpdate) return false
    if (decision.kind == UpdateDecisionKind.MANDATORY_UPDATE) return true
    if (!preferences.autoDownload) return false
    if (preferences.meteredConnection) return false
    return true
}

/** Rollback eligibility after installing [installed] over [previous]. */
public data class RollbackEligibility(
    public val eligible: Boolean,
    public val reason: String,
    public val dataLossRisk: Boolean,
)

/**
 * Rollback is refused when the new version migrated the schema beyond what
 * the old version reads, unless a pre-update backup exists.
 */
public fun rollbackEligibility(
    previousVersion: SemVer,
    installedVersion: SemVer,
    previousSchemaVersion: Int,
    installedSchemaVersion: Int,
    hasPreUpdateBackup: Boolean,
    daysSinceInstall: Int,
    rollbackWindowDays: Int = 30,
): RollbackEligibility {
    if (installedVersion <= previousVersion) {
        return RollbackEligibility(false, "installed version is not newer than the rollback target", false)
    }
    if (daysSinceInstall > rollbackWindowDays) {
        return RollbackEligibility(false, "rollback window of $rollbackWindowDays days has passed", false)
    }
    if (installedSchemaVersion > previousSchemaVersion && !hasPreUpdateBackup) {
        return RollbackEligibility(
            false,
            "schema migrated v$previousSchemaVersion -> v$installedSchemaVersion and no pre-update backup exists",
            true,
        )
    }
    return RollbackEligibility(
        true,
        if (installedSchemaVersion > previousSchemaVersion) {
            "rollback restores the pre-update backup; work since the update is lost"
        } else {
            "schema unchanged; rollback is a binary swap"
        },
        installedSchemaVersion > previousSchemaVersion,
    )
}

/** One release-notes section, parsed from markdown-ish text. */
public data class ReleaseNoteSection(
    public val heading: String,
    public val items: List<String>,
)

/** Parses `## Heading` + `- item` release notes; text before a heading is "General". */
public fun parseReleaseNotes(text: String): List<ReleaseNoteSection> {
    val sections = ArrayList<Pair<String, MutableList<String>>>()
    var currentHeading = "General"
    var currentItems = ArrayList<String>()

    fun flush() {
        if (currentItems.isNotEmpty()) sections.add(currentHeading to currentItems)
        currentItems = ArrayList()
    }
    for (rawLine in text.lines()) {
        val line = rawLine.trim()
        when {
            line.startsWith("## ") -> {
                flush()
                currentHeading = line.removePrefix("## ").trim()
            }
            line.startsWith("# ") -> {
                flush()
                currentHeading = line.removePrefix("# ").trim()
            }
            line.startsWith("- ") || line.startsWith("* ") ->
                currentItems.add(line.drop(2).trim())
            line.isNotEmpty() -> currentItems.add(line)
        }
    }
    flush()
    return sections.map { (heading, items) -> ReleaseNoteSection(heading, items.toList()) }
}

/** Staged rollout schedule: percent by days since release. */
public data class RolloutSchedule(
    public val steps: List<Pair<Int, Double>>,
) {
    init {
        platformRequire(steps.isNotEmpty(), "rollout.empty", "schedule needs at least one step")
        platformRequire(steps.all { it.first >= 0 && it.second in 0.0..100.0 }, "rollout.step", "bad rollout step")
        platformRequire(
            steps.zipWithNext().all { (a, b) ->
                b.first > a.first && b.second >= a.second
            },
            "rollout.order",
            "rollout must increase over time",
        )
    }

    /** Percent in effect [daysSinceRelease] days after release. */
    public fun percentAt(daysSinceRelease: Int): Double {
        var percent = 0.0
        for ((day, value) in steps) {
            if (daysSinceRelease >= day) percent = value
        }
        return percent
    }

    public fun fullyRolledOutAtDay(): Int? = steps.firstOrNull { it.second >= 100.0 }?.first
}

/** Policy attached to an update channel. */
public data class UpdateChannelPolicy(
    public val channel: UpdateChannel,
    public val cadenceDays: Int,
    public val prereleaseAllowed: Boolean,
    public val autoInstallByDefault: Boolean,
    public val supportMonths: Int,
    public val description: String,
)

/** Shipped channel policies. */
public object UpdateChannels {
    public val policies: List<UpdateChannelPolicy> =
        listOf(
            UpdateChannelPolicy(
                channel = UpdateChannel.NIGHTLY,
                cadenceDays = 1,
                prereleaseAllowed = true,
                autoInstallByDefault = true,
                supportMonths = 1,
                description = "daily builds for development; may break",
            ),
            UpdateChannelPolicy(
                channel = UpdateChannel.BETA,
                cadenceDays = 14,
                prereleaseAllowed = true,
                autoInstallByDefault = false,
                supportMonths = 3,
                description = "feature-complete previews for testers",
            ),
            UpdateChannelPolicy(
                channel = UpdateChannel.STABLE,
                cadenceDays = 30,
                prereleaseAllowed = false,
                autoInstallByDefault = false,
                supportMonths = 12,
                description = "monthly stable releases for everyone",
            ),
            UpdateChannelPolicy(
                channel = UpdateChannel.LTS,
                cadenceDays = 90,
                prereleaseAllowed = false,
                autoInstallByDefault = false,
                supportMonths = 24,
                description = "quarterly long-term support releases",
            ),
        )

    public fun policyFor(channel: UpdateChannel): UpdateChannelPolicy = policies.first { it.channel == channel }

    /** Named rollout schedules shipped with the factory. */
    public val schedules: Map<String, RolloutSchedule> =
        mapOf(
            "cautious" to RolloutSchedule(listOf(0 to 1.0, 2 to 5.0, 5 to 25.0, 9 to 50.0, 14 to 100.0)),
            "standard" to RolloutSchedule(listOf(0 to 5.0, 1 to 25.0, 3 to 50.0, 7 to 100.0)),
            "fast" to RolloutSchedule(listOf(0 to 25.0, 1 to 100.0)),
            "immediate" to RolloutSchedule(listOf(0 to 100.0)),
            "security-fix" to RolloutSchedule(listOf(0 to 50.0, 1 to 100.0)),
        )
}
