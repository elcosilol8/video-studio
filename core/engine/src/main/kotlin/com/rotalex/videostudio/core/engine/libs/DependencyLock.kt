package com.rotalex.videostudio.core.engine.libs

/**
 * Dependency lockfile + upgrade planning (#96).
 *
 * The catalog records what we chose; the lockfile records what a
 * build actually resolved (including transitives), so a silent
 * transitive bump shows up as a diff a human reviews. Upgrade
 * planning classifies each bump (patch/minor/major/pre-release) and
 * applies the policy: patches auto, minors reviewed, majors and
 * license changes blocked until the doc is updated.
 */

data class LockedDependency(
    val group: String,
    val artifact: String,
    val version: String,
    val scope: String = "runtime",
    val checksumSha256: String? = null,
) {
    val coordinate: String get() = "$group:$artifact:$version"
    val moduleKey: String get() = "$group:$artifact"
    val semVer: SemVer? get() = SemVer.parse(version)
}

data class Lockfile(
    val generatedOnIso: String,
    val dependencies: List<LockedDependency>,
) {
    fun byModule(): Map<String, LockedDependency> = dependencies.associateBy { it.moduleKey }

    fun render(): String {
        val sb = StringBuilder()
        sb.append("# video-studio dependency lockfile v1\n")
        sb.append("# generated: $generatedOnIso\n")
        for (dependency in dependencies.sortedBy { it.coordinate }) {
            sb.append(dependency.coordinate)
            sb.append(" scope=").append(dependency.scope)
            dependency.checksumSha256?.let { sb.append(" sha256=").append(it) }
            sb.append('\n')
        }
        return sb.toString()
    }

    companion object {
        fun parse(text: String): LibResult<Lockfile> =
            LibResult.catching {
                var generatedOn = ""
                val dependencies = mutableListOf<LockedDependency>()
                for ((index, rawLine) in text.lineSequence().withIndex()) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    if (line.startsWith("#")) {
                        if (line.startsWith("# generated:")) {
                            generatedOn = line.removePrefix("# generated:").trim()
                        }
                        continue
                    }
                    val parts = line.split(Regex("\\s+"))
                    val coordinate = parts[0].split(':')
                    if (coordinate.size != 3) {
                        libFail(LibError.ParseFailure("lockfile line ${index + 1}: bad coordinate '${parts[0]}'", index))
                    }
                    var scope = "runtime"
                    var checksum: String? = null
                    for (part in parts.drop(1)) {
                        when {
                            part.startsWith("scope=") -> scope = part.removePrefix("scope=")
                            part.startsWith("sha256=") -> checksum = part.removePrefix("sha256=")
                            else -> libFail(LibError.ParseFailure("lockfile line ${index + 1}: unknown field '$part'", index))
                        }
                    }
                    dependencies += LockedDependency(coordinate[0], coordinate[1], coordinate[2], scope, checksum)
                }
                val duplicates = dependencies.groupBy { it.moduleKey }.filterValues { it.size > 1 }.keys
                if (duplicates.isNotEmpty()) {
                    libFail(LibError.InvalidInput("lockfile has duplicate modules: $duplicates"))
                }
                Lockfile(generatedOn, dependencies)
            }

        fun fromCatalog(
            libraries: List<LibraryDescriptor>,
            generatedOnIso: String,
            includeTransitives: Boolean = false,
        ): Lockfile {
            val dependencies = mutableListOf<LockedDependency>()
            for (library in libraries) {
                dependencies += LockedDependency(library.group, library.artifact, library.version.toString())
                if (includeTransitives) {
                    for (transitive in library.transitiveDeps) {
                        val parts = transitive.split(':')
                        if (parts.size == 2) {
                            dependencies += LockedDependency(parts[0], parts[1], "transitive")
                        }
                    }
                }
            }
            return Lockfile(
                generatedOnIso,
                dependencies.distinctBy { it.moduleKey }.sortedBy { it.coordinate },
            )
        }
    }
}

enum class BumpKind { NONE, PATCH, MINOR, MAJOR, PRERELEASE, DOWNGRADE, UNKNOWN }

data class DependencyChange(
    val moduleKey: String,
    val fromVersion: String?,
    val toVersion: String?,
    val bump: BumpKind,
    val checksumChanged: Boolean = false,
) {
    val isAddition: Boolean get() = fromVersion == null
    val isRemoval: Boolean get() = toVersion == null
}

object LockfileDiff {
    fun classify(
        from: SemVer?,
        to: SemVer?,
    ): BumpKind {
        if (from == null || to == null) return BumpKind.UNKNOWN
        if (from == to) return BumpKind.NONE
        if (to < from) return BumpKind.DOWNGRADE
        if (!to.isStable || !from.isStable) return BumpKind.PRERELEASE
        return when {
            to.major != from.major -> BumpKind.MAJOR
            to.minor != from.minor -> BumpKind.MINOR
            else -> BumpKind.PATCH
        }
    }

    fun diff(
        old: Lockfile,
        new: Lockfile,
    ): List<DependencyChange> {
        val oldByModule = old.byModule()
        val newByModule = new.byModule()
        val changes = mutableListOf<DependencyChange>()
        for (key in (oldByModule.keys + newByModule.keys).sorted()) {
            val from = oldByModule[key]
            val to = newByModule[key]
            when {
                from == null && to != null ->
                    changes +=
                        DependencyChange(
                            key,
                            null,
                            to.version,
                            BumpKind.UNKNOWN,
                        )
                from != null && to == null ->
                    changes +=
                        DependencyChange(
                            key,
                            from.version,
                            null,
                            BumpKind.UNKNOWN,
                        )
                from != null && to != null && (from.version != to.version || from.checksumSha256 != to.checksumSha256) ->
                    changes +=
                        DependencyChange(
                            key,
                            from.version,
                            to.version,
                            classify(from.semVer, to.semVer),
                            checksumChanged =
                                from.checksumSha256 != to.checksumSha256 &&
                                    from.checksumSha256 != null &&
                                    to.checksumSha256 != null,
                        )
            }
        }
        return changes
    }
}

enum class UpgradeDecision { AUTO_APPROVE, NEEDS_REVIEW, BLOCKED }

data class UpgradeAssessment(
    val change: DependencyChange,
    val decision: UpgradeDecision,
    val reasons: List<String>,
)

object UpgradePolicy {
    /**
     * Policy: patch bumps of known libraries auto-approve; minor and
     * additions need review; major, downgrade, pre-release adoption,
     * checksum change without version change, and removals of chosen
     * libraries are blocked until a human updates the investigation.
     */
    fun assess(
        changes: List<DependencyChange>,
        catalog: List<LibraryDescriptor> = LibraryCatalog.ALL,
    ): List<UpgradeAssessment> {
        val chosenModules =
            LibraryCatalog.CHOSEN.values
                .map { "${it.group}:${it.artifact}" }
                .toSet()
        val knownModules = catalog.map { "${it.group}:${it.artifact}" }.toSet()
        return changes.map { change ->
            val reasons = mutableListOf<String>()
            var decision = UpgradeDecision.AUTO_APPROVE

            fun raise(
                to: UpgradeDecision,
                reason: String,
            ) {
                if (to.ordinal > decision.ordinal) decision = to
                reasons += reason
            }
            when {
                change.isAddition ->
                    raise(
                        UpgradeDecision.NEEDS_REVIEW,
                        "new dependency ${change.moduleKey} ${change.toVersion} needs license/target audit",
                    )
                change.isRemoval -> {
                    if (change.moduleKey in chosenModules) {
                        raise(UpgradeDecision.BLOCKED, "removes a chosen library; update the decision doc first")
                    } else {
                        raise(UpgradeDecision.NEEDS_REVIEW, "dependency removed")
                    }
                }
                else ->
                    when (change.bump) {
                        BumpKind.PATCH -> reasons += "patch bump ${change.fromVersion} -> ${change.toVersion}"
                        BumpKind.MINOR ->
                            raise(
                                UpgradeDecision.NEEDS_REVIEW,
                                "minor bump ${change.fromVersion} -> ${change.toVersion}: check changelog + targets",
                            )
                        BumpKind.MAJOR ->
                            raise(
                                UpgradeDecision.BLOCKED,
                                "major bump ${change.fromVersion} -> ${change.toVersion}: re-run the #96 investigation",
                            )
                        BumpKind.PRERELEASE ->
                            raise(
                                UpgradeDecision.BLOCKED,
                                "pre-release ${change.toVersion}: not for production pins",
                            )
                        BumpKind.DOWNGRADE ->
                            raise(
                                UpgradeDecision.BLOCKED,
                                "downgrade ${change.fromVersion} -> ${change.toVersion}",
                            )
                        BumpKind.NONE -> Unit
                        BumpKind.UNKNOWN ->
                            raise(
                                UpgradeDecision.NEEDS_REVIEW,
                                "unparseable version change ${change.fromVersion} -> ${change.toVersion}",
                            )
                    }
            }
            if (change.checksumChanged && change.bump == BumpKind.NONE) {
                raise(
                    UpgradeDecision.BLOCKED,
                    "checksum changed without version change (possible artifact substitution)",
                )
            }
            if (change.moduleKey !in knownModules && !change.isRemoval) {
                raise(UpgradeDecision.NEEDS_REVIEW, "module not in the investigated catalog")
            }
            UpgradeAssessment(change, decision, reasons)
        }
    }

    fun summary(assessments: List<UpgradeAssessment>): String {
        val sb = StringBuilder()
        for (assessment in assessments) {
            val change = assessment.change
            sb.append(
                when (assessment.decision) {
                    UpgradeDecision.AUTO_APPROVE -> "AUTO   "
                    UpgradeDecision.NEEDS_REVIEW -> "REVIEW "
                    UpgradeDecision.BLOCKED -> "BLOCK  "
                },
            )
            sb.append(change.moduleKey)
            sb.append(' ').append(change.fromVersion ?: "-")
            sb.append(" -> ").append(change.toVersion ?: "-")
            if (assessment.reasons.isNotEmpty()) {
                sb.append(" (").append(assessment.reasons.joinToString("; ")).append(')')
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}

// ---------------------------------------------------------------------------
// Capability matrix: what each backend can do on each target
// ---------------------------------------------------------------------------

enum class Capability {
    LOTTIE_RENDER,
    LOTTIE_EXPRESSIONS,
    DOTLOTTIE,
    JS_EVALUATE,
    JS_MODULES,
    JS_BYTECODE_CACHE,
    WASM_INTERPRET,
    WASM_AOT,
    WASM_WASI,
    WASM_SIMD,
    WASM_MEMORY64,
    IMAGE_DECODE,
    IMAGE_ANIMATED,
    FONT_SHAPE_COMPLEX,
    FONT_VARIABLE,
    AUDIO_DECODE_COMPRESSED,
    AUDIO_ENCODE,
}

data class CapabilitySupport(
    val libraryId: String,
    val capability: Capability,
    val targets: Set<LibTarget>,
    val note: String = "",
)

object CapabilityMatrix {
    private val cmp =
        setOf(
            LibTarget.JVM,
            LibTarget.ANDROID,
            LibTarget.IOS_ARM64,
            LibTarget.MACOS_ARM64,
            LibTarget.JS,
            LibTarget.WASM_JS,
        )
    private val nativeJs =
        setOf(
            LibTarget.JVM,
            LibTarget.ANDROID,
            LibTarget.IOS_ARM64,
            LibTarget.MACOS_ARM64,
            LibTarget.LINUX_X64,
            LibTarget.MINGW_X64,
        )

    val SUPPORT: List<CapabilitySupport> =
        listOf(
            CapabilitySupport("compottie", Capability.LOTTIE_RENDER, cmp),
            CapabilitySupport("compottie", Capability.LOTTIE_EXPRESSIONS, cmp),
            CapabilitySupport("compottie", Capability.DOTLOTTIE, cmp, "via compottie-dot module"),
            CapabilitySupport("compottie-lite", Capability.LOTTIE_RENDER, cmp),
            CapabilitySupport("compottie-lite", Capability.DOTLOTTIE, cmp, "via compottie-dot module"),
            CapabilitySupport("quickjs-kt", Capability.JS_EVALUATE, nativeJs),
            CapabilitySupport("quickjs-kt", Capability.JS_MODULES, nativeJs),
            CapabilitySupport("quickjs-kt", Capability.JS_BYTECODE_CACHE, nativeJs),
            CapabilitySupport("zipline", Capability.JS_EVALUATE, nativeJs - LibTarget.MINGW_X64),
            CapabilitySupport("zipline", Capability.JS_MODULES, nativeJs - LibTarget.MINGW_X64),
            CapabilitySupport("chicory", Capability.WASM_INTERPRET, setOf(LibTarget.JVM, LibTarget.ANDROID)),
            CapabilitySupport("chicory", Capability.WASM_AOT, setOf(LibTarget.JVM), "compiler to Java bytecode"),
            CapabilitySupport("chicory", Capability.WASM_WASI, setOf(LibTarget.JVM, LibTarget.ANDROID), "preview1 module"),
            CapabilitySupport("chasm", Capability.WASM_INTERPRET, cmp + LibTarget.LINUX_X64 + LibTarget.MINGW_X64),
            CapabilitySupport("chasm", Capability.WASM_WASI, cmp, "preview1 via host library"),
            CapabilitySupport("coil", Capability.IMAGE_DECODE, cmp),
            CapabilitySupport("coil", Capability.IMAGE_ANIMATED, setOf(LibTarget.ANDROID), "GIF/video Android-only"),
            CapabilitySupport("harfbuzz-kmp", Capability.FONT_SHAPE_COMPLEX, nativeJs + LibTarget.WASM_JS, "unverified license; optional"),
            CapabilitySupport("harfbuzz-kmp", Capability.FONT_VARIABLE, nativeJs + LibTarget.WASM_JS),
        )

    fun supports(
        libraryId: String,
        capability: Capability,
        target: LibTarget,
    ): Boolean = SUPPORT.any { it.libraryId == libraryId && it.capability == capability && target in it.targets }

    fun librariesFor(
        capability: Capability,
        target: LibTarget,
    ): List<String> =
        SUPPORT
            .filter { it.capability == capability && target in it.targets }
            .map { it.libraryId }
            .distinct()
            .sorted()

    /** Capabilities with no backend on [target]: the gaps a release must declare. */
    fun gaps(
        target: LibTarget,
        required: Set<Capability>,
    ): Set<Capability> = required.filter { librariesFor(it, target).isEmpty() }.toSet()

    fun markdownTable(targets: List<LibTarget>): String {
        val sb = StringBuilder()
        sb.append("| Capability |")
        for (target in targets) sb.append(" ${target.gradleName} |")
        sb.append('\n').append("|---|")
        repeat(targets.size) { sb.append("---|") }
        sb.append('\n')
        for (capability in Capability.entries) {
            sb.append("| ${capability.name.lowercase().replace('_', ' ')} |")
            for (target in targets) {
                val libraries = librariesFor(capability, target)
                sb.append(' ').append(if (libraries.isEmpty()) "—" else libraries.joinToString(", ")).append(" |")
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}
