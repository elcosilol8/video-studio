package com.rotalex.videostudio.core.engine.plugins

/**
 * Trust/execution level of a plugin.
 *
 * - [L0_SIGNED]: first-party or store-signed bundle; may request the full
 *   capability set, still subject to grants.
 * - [L1_PURE_FUNCTION]: untrusted pure function (Wasm): numeric in/out, no
 *   host imports beyond deterministic math, hard fuel/memory limits.
 * - [L2_DISPLAY_LIST]: untrusted generator that may only emit a validated
 *   display list; it never touches pixels, files or the network.
 */
public enum class PluginLevel {
    L0_SIGNED,
    L1_PURE_FUNCTION,
    L2_DISPLAY_LIST,
    ;

    /** True when a valid signature is mandatory at this level. */
    public val requiresSignature: Boolean get() = this == L0_SIGNED

    /** True when the plugin runs inside the Wasm sandbox. */
    public val sandboxed: Boolean get() = this != L0_SIGNED

    /** Capabilities that may ever be granted at this level. */
    public val maxCapabilities: Set<Capability>
        get() =
            when (this) {
                L0_SIGNED -> Capability.entries.toSet()
                L1_PURE_FUNCTION -> setOf(Capability.DETERMINISTIC_MATH, Capability.LOG)
                L2_DISPLAY_LIST ->
                    setOf(
                        Capability.DETERMINISTIC_MATH,
                        Capability.LOG,
                        Capability.EMIT_DISPLAY_LIST,
                        Capability.READ_TIMELINE_SNAPSHOT,
                    )
            }

    /** True when [capability] can be granted at this level at all. */
    public fun allows(capability: Capability): Boolean = capability in maxCapabilities
}

/** A host capability a plugin may request; grants are explicit and audited. */
public enum class Capability {
    DETERMINISTIC_MATH,
    LOG,
    EMIT_DISPLAY_LIST,
    READ_TIMELINE_SNAPSHOT,
    READ_ASSET_BYTES,
    WRITE_EXPORT_FILE,
    NETWORK_FETCH,
    CLOCK,
    RANDOM,
}

/** Semantic version with ordering. */
public data class PluginVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<PluginVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) { "version parts must be >= 0" }
    }

    override fun compareTo(other: PluginVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    /** True when this version is API-compatible with [other] (same major). */
    public fun isCompatibleWith(other: PluginVersion): Boolean = major == other.major && this >= other

    override fun toString(): String = "$major.$minor.$patch"

    public companion object {
        /** Parses `major.minor.patch`; null when malformed. */
        public fun parse(text: String): PluginVersion? {
            val parts = text.trim().split('.')
            if (parts.size != 3) return null
            val numbers = parts.map { it.toIntOrNull() ?: return null }
            if (numbers.any { it < 0 }) return null
            return PluginVersion(numbers[0], numbers[1], numbers[2])
        }
    }
}

/** Resource limits enforced by the sandbox for one plugin invocation. */
public data class PluginLimits(
    val maxFuel: Long = 1_000_000L,
    val maxMemoryPages: Int = 16,
    val maxDisplayCommands: Int = 4_096,
    val maxLogLines: Int = 64,
    val maxOutputBytes: Int = 1_048_576,
    val deadlineNanos: Long = 250_000_000L,
) {
    init {
        require(maxFuel > 0L) { "maxFuel must be positive" }
        require(maxMemoryPages in 1..256) { "maxMemoryPages must be in 1..256" }
        require(maxDisplayCommands > 0) { "maxDisplayCommands must be positive" }
        require(maxLogLines >= 0) { "maxLogLines must be >= 0" }
        require(maxOutputBytes > 0) { "maxOutputBytes must be positive" }
        require(deadlineNanos > 0L) { "deadlineNanos must be positive" }
    }

    /** Memory ceiling in bytes (64 KiB Wasm pages). */
    public val maxMemoryBytes: Long get() = maxMemoryPages.toLong() * 65_536L

    /** The tighter of this and [other], field by field. */
    public fun intersect(other: PluginLimits): PluginLimits =
        PluginLimits(
            maxFuel = minOf(maxFuel, other.maxFuel),
            maxMemoryPages = minOf(maxMemoryPages, other.maxMemoryPages),
            maxDisplayCommands = minOf(maxDisplayCommands, other.maxDisplayCommands),
            maxLogLines = minOf(maxLogLines, other.maxLogLines),
            maxOutputBytes = minOf(maxOutputBytes, other.maxOutputBytes),
            deadlineNanos = minOf(deadlineNanos, other.deadlineNanos),
        )

    public companion object {
        /** Default limits per level; untrusted levels are far tighter. */
        public fun forLevel(level: PluginLevel): PluginLimits =
            when (level) {
                PluginLevel.L0_SIGNED ->
                    PluginLimits(
                        maxFuel = 100_000_000L,
                        maxMemoryPages = 256,
                        maxDisplayCommands = 65_536,
                        maxLogLines = 1_024,
                        maxOutputBytes = 64 * 1_048_576,
                        deadlineNanos = 5_000_000_000L,
                    )
                PluginLevel.L1_PURE_FUNCTION -> PluginLimits()
                PluginLevel.L2_DISPLAY_LIST ->
                    PluginLimits(
                        maxFuel = 4_000_000L,
                        maxMemoryPages = 32,
                        maxDisplayCommands = 4_096,
                        maxLogLines = 64,
                        maxOutputBytes = 4 * 1_048_576,
                        deadlineNanos = 500_000_000L,
                    )
            }
    }
}

/**
 * Plugin manifest: the signed, canonical description of a bundle. The
 * signature covers [canonicalBytes]; any field change invalidates it.
 */
public data class PluginManifest(
    val id: String,
    val name: String,
    val version: PluginVersion,
    val level: PluginLevel,
    val entryPoint: String,
    val requestedCapabilities: Set<Capability>,
    val limits: PluginLimits,
    val publisherKeyId: String,
    val moduleSha256Hex: String,
) {
    init {
        require(ID_PATTERN.matches(id)) { "plugin id must be reverse-domain-ish: $id" }
        require(name.isNotBlank()) { "name must not be blank" }
        require(entryPoint.isNotBlank()) { "entryPoint must not be blank" }
        require(publisherKeyId.isNotBlank()) { "publisherKeyId must not be blank" }
        require(moduleSha256Hex.length == 64 && moduleSha256Hex.all { it in '0'..'9' || it in 'a'..'f' }) {
            "moduleSha256Hex must be 64 lowercase hex chars"
        }
    }

    /** Requested capabilities that this level can never grant. */
    public fun ungrantableCapabilities(): Set<Capability> = requestedCapabilities.filter { !level.allows(it) }.toSet()

    /** True when every requested capability is grantable at this level. */
    public fun isLevelConsistent(): Boolean = ungrantableCapabilities().isEmpty()

    /**
     * Canonical serialization covered by the signature: sorted, escaped,
     * one field per line. Deterministic across runs and platforms.
     */
    public fun canonicalBytes(): ByteArray {
        val caps = requestedCapabilities.map { it.name }.sorted().joinToString(",")
        val text =
            buildString {
                append("videostudio-plugin-manifest/v1\n")
                append("id=").append(escape(id)).append('\n')
                append("name=").append(escape(name)).append('\n')
                append("version=").append(version).append('\n')
                append("level=").append(level.name).append('\n')
                append("entry=").append(escape(entryPoint)).append('\n')
                append("capabilities=").append(caps).append('\n')
                append("fuel=").append(limits.maxFuel).append('\n')
                append("memoryPages=").append(limits.maxMemoryPages).append('\n')
                append("displayCommands=").append(limits.maxDisplayCommands).append('\n')
                append("logLines=").append(limits.maxLogLines).append('\n')
                append("outputBytes=").append(limits.maxOutputBytes).append('\n')
                append("deadlineNanos=").append(limits.deadlineNanos).append('\n')
                append("publisher=").append(escape(publisherKeyId)).append('\n')
                append("moduleSha256=").append(moduleSha256Hex).append('\n')
            }
        return text.encodeToByteArray()
    }

    public companion object {
        private val ID_PATTERN: Regex = Regex("[a-z0-9]+(\\.[a-z0-9-]+)+")

        private fun escape(value: String): String = value.replace("\\", "\\\\").replace("\n", "\\n").replace("=", "\\=")
    }
}

/** A signed plugin bundle: manifest, module bytes and detached signature. */
public class PluginBundle(
    public val manifest: PluginManifest,
    public val moduleBytes: ByteArray,
    public val signature: ByteArray,
) {
    /** True when the module bytes hash to the manifest digest. */
    public fun moduleDigestMatches(): Boolean = Sha256.hex(moduleBytes) == manifest.moduleSha256Hex

    /** Bundle size in bytes (module + signature). */
    public val sizeBytes: Int get() = moduleBytes.size + signature.size
}

/** Result of admitting a plugin bundle for execution. */
public sealed interface AdmissionResult {
    /** Admitted with the granted capability set and effective limits. */
    public data class Admitted(
        val manifest: PluginManifest,
        val grantedCapabilities: Set<Capability>,
        val effectiveLimits: PluginLimits,
    ) : AdmissionResult

    /** Refused; [reasons] lists every failing check, not just the first. */
    public data class Rejected(
        val reasons: List<String>,
    ) : AdmissionResult
}

/**
 * Admission policy: signature, digest, level consistency and capability
 * grants are all checked and every failure is reported at once so a
 * publisher can fix a bundle in one round trip.
 */
public class PluginAdmission(
    private val verifier: SignatureVerifier,
    private val hostCeiling: PluginLimits = PluginLimits.forLevel(PluginLevel.L0_SIGNED),
) {
    /**
     * Admits [bundle] when [userGranted] covers its requests. L0 requires a
     * valid signature; L1/L2 signatures are verified when present but the
     * sandbox, not the signature, is their safety boundary.
     */
    public fun admit(
        bundle: PluginBundle,
        userGranted: Set<Capability>,
    ): AdmissionResult {
        val manifest = bundle.manifest
        val reasons = ArrayList<String>()
        if (!bundle.moduleDigestMatches()) {
            reasons.add("module digest does not match manifest")
        }
        if (!manifest.isLevelConsistent()) {
            reasons.add(
                "capabilities not grantable at ${manifest.level}: " +
                    manifest.ungrantableCapabilities().joinToString(",") { it.name },
            )
        }
        val missing = manifest.requestedCapabilities - userGranted
        if (missing.isNotEmpty()) {
            reasons.add("capabilities not granted: " + missing.joinToString(",") { it.name })
        }
        if (manifest.level.requiresSignature || bundle.signature.isNotEmpty()) {
            when (val result = verifier.verify(manifest, bundle.signature)) {
                is SignatureResult.Valid -> Unit
                is SignatureResult.Invalid -> reasons.add("signature invalid: ${result.reason}")
                is SignatureResult.UnknownKey -> reasons.add("unknown publisher key: ${result.keyId}")
                is SignatureResult.RevokedKey -> reasons.add("revoked publisher key: ${result.keyId}")
            }
        }
        if (reasons.isNotEmpty()) return AdmissionResult.Rejected(reasons)
        val levelLimits = PluginLimits.forLevel(manifest.level)
        val effective = manifest.limits.intersect(levelLimits).intersect(hostCeiling)
        return AdmissionResult.Admitted(manifest, manifest.requestedCapabilities, effective)
    }
}
