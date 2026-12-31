package com.rotalex.videostudio.core.engine.libs

/**
 * The investigated library catalog (#96) plus the machinery that
 * consumes it: version-catalog generation, SBOM, license notices,
 * dependency audit and adapter wiring.
 *
 * Every entry below is a fact recorded on 2026-12-30 from Maven
 * Central / GitHub / project docs (URLs in docs/numero-96.md). Sizes
 * are approximate artifact sizes where known and null where not
 * measured — never invented. Re-audit cadence: before each release,
 * [LibraryAudit] flags entries whose investigation is stale.
 */

object LibraryCatalog {
    const val INVESTIGATED_ON: String = "2026-12-30"

    private fun targets(vararg targets: LibTarget): Set<LibTarget> = targets.toSet()

    private val CMP_TARGETS =
        targets(
            LibTarget.JVM,
            LibTarget.ANDROID,
            LibTarget.IOS_ARM64,
            LibTarget.IOS_SIMULATOR_ARM64,
            LibTarget.MACOS_ARM64,
            LibTarget.MACOS_X64,
            LibTarget.JS,
            LibTarget.WASM_JS,
        )

    val COMPOTTIE =
        LibraryDescriptor(
            id = "compottie",
            displayName = "Compottie",
            role = LibraryRole.LOTTIE_RENDERER,
            group = "io.github.alexzhirkevich",
            artifact = "compottie",
            version = SemVer(2, 4, 0),
            license = LicenseExpression.Single(License.MIT),
            targets = CMP_TARGETS,
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-12-01",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            transitiveDeps =
                listOf(
                    "org.jetbrains.compose.foundation:foundation",
                    "org.jetbrains.kotlinx:kotlinx-serialization-json",
                    "org.jetbrains.kotlinx:kotlinx-coroutines-core",
                ),
            repositoryUrl = "https://github.com/AlexZhirkevich/compottie",
            notes = "Pure-Kotlin renderer since v2.0 (no platform delegates); compottie-lite drops expressions at ~half size; compottie-dot adds dotLottie; compottie-network adds Ktor loading. Lottie 1.0 compliance badge.",
            risks =
                listOf(
                    "Single-maintainer project (~700 stars)",
                    "Feature parity is per supported_features.md, not full After Effects",
                    "Compose Multiplatform version lockstep (compatibility table per release)",
                ),
        )

    val COMPOTTIE_LITE =
        COMPOTTIE.copy(
            id = "compottie-lite",
            artifact = "compottie-lite",
            notes = "Same renderer without expressions support; about 2x smaller. Default choice when LottieAuditor finds no expressions.",
        )

    val LOTTIE_ANDROID =
        LibraryDescriptor(
            id = "lottie-android",
            displayName = "Airbnb Lottie (Android)",
            role = LibraryRole.LOTTIE_RENDERER,
            group = "com.airbnb.android",
            artifact = "lottie",
            version = SemVer(6, 6, 0),
            license = LicenseExpression.Single(License.APACHE_2),
            targets = targets(LibTarget.ANDROID),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-01-01",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            repositoryUrl = "https://github.com/airbnb/lottie-android",
            notes = "Rejected: Android-only delegate; no JVM/desktop/iOS-shared path, so renders would differ per platform and the factory could not run headless on JVM.",
            risks = listOf("Android only"),
        )

    val QUICKJS_KT =
        LibraryDescriptor(
            id = "quickjs-kt",
            displayName = "quickjs-kt",
            role = LibraryRole.JS_ENGINE,
            group = "io.github.dokar3",
            artifact = "quickjs-kt",
            version = SemVer(1, 1, 0),
            license = LicenseExpression.Single(License.APACHE_2),
            targets =
                targets(
                    LibTarget.JVM,
                    LibTarget.ANDROID,
                    LibTarget.IOS_ARM64,
                    LibTarget.IOS_SIMULATOR_ARM64,
                    LibTarget.MACOS_ARM64,
                    LibTarget.MACOS_X64,
                    LibTarget.LINUX_X64,
                    LibTarget.LINUX_ARM64,
                    LibTarget.MINGW_X64,
                ),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-12-18",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = true,
            transitiveDeps = listOf("org.jetbrains.kotlinx:kotlinx-coroutines-core"),
            repositoryUrl = "https://github.com/dokar3/quickjs-kt",
            notes = "Idiomatic Kotlin QuickJS binding: coroutine async, ES modules with lazy loading + bytecode cache, interruption/timeouts, QuickJS 2025-04-26, Android 64KB page size. Chosen for ad-hoc preset/plugin scripts.",
            risks =
                listOf(
                    "Native QuickJS per ABI (JNI on JVM/Android, cinterop on Native)",
                    "Younger/smaller than Zipline (~170 stars); API still moving (1.1.x)",
                    "Desktop JVM unit tests need the -jvm artifact, not the Android one",
                ),
        )

    val ZIPLINE =
        LibraryDescriptor(
            id = "zipline",
            displayName = "Zipline (Cash App)",
            role = LibraryRole.JS_ENGINE,
            group = "app.cash.zipline",
            artifact = "zipline",
            version = SemVer(1, 28, 0),
            license = LicenseExpression.Single(License.APACHE_2),
            targets =
                targets(
                    LibTarget.JVM,
                    LibTarget.ANDROID,
                    LibTarget.IOS_ARM64,
                    LibTarget.IOS_SIMULATOR_ARM64,
                    LibTarget.MACOS_ARM64,
                    LibTarget.MACOS_X64,
                    LibTarget.LINUX_X64,
                ),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-09-29",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = true,
            transitiveDeps =
                listOf(
                    "org.jetbrains.kotlinx:kotlinx-coroutines-core",
                    "org.jetbrains.kotlinx:kotlinx-serialization-json",
                    "com.squareup.okio:okio",
                ),
            repositoryUrl = "https://github.com/cashapp/zipline",
            notes = "Alternative kept documented: best-in-class for signed downloadable Kotlin/JS bundles (Ed25519/ECDSA manifest verification, source maps). Not chosen as primary because its model is compiled guest modules, not arbitrary preset scripts; revisit if downloadable preset packs ship.",
            risks =
                listOf(
                    "Guest code must be Kotlin/JS compiled to .zipline bundles",
                    "Heavier loader/manifest machinery than ad-hoc evaluation needs",
                ),
        )

    val CHICORY =
        LibraryDescriptor(
            id = "chicory",
            displayName = "Chicory",
            role = LibraryRole.WASM_RUNTIME,
            group = "com.dylibso.chicory",
            artifact = "runtime",
            version = SemVer(1, 7, 5),
            license = LicenseExpression.Single(License.APACHE_2),
            targets = targets(LibTarget.JVM, LibTarget.ANDROID),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-03-01",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            repositoryUrl = "https://github.com/dylibso/chicory",
            notes = "JVM-native Wasm runtime, zero JNI; interpreter + AOT compiler to Java bytecode; WASI preview1 module; used by Bazel 8 bootstrapping. Chosen for JVM/desktop factory nodes.",
            risks =
                listOf(
                    "JVM only (no iOS/Native/JS targets)",
                    "AOT compiler output must be validated per module for determinism",
                ),
        )

    val CHASM =
        LibraryDescriptor(
            id = "chasm",
            displayName = "Chasm",
            role = LibraryRole.WASM_RUNTIME,
            group = "io.github.charlietap.chasm",
            artifact = "chasm",
            version = SemVer(2, 5, 0),
            license =
                LicenseExpression.Or(
                    LicenseExpression.Single(License.MIT),
                    LicenseExpression.Single(License.APACHE_2),
                ),
            targets =
                targets(
                    LibTarget.JVM,
                    LibTarget.ANDROID,
                    LibTarget.IOS_ARM64,
                    LibTarget.IOS_SIMULATOR_ARM64,
                    LibTarget.MACOS_ARM64,
                    LibTarget.LINUX_X64,
                    LibTarget.LINUX_ARM64,
                    LibTarget.MINGW_X64,
                    LibTarget.JS,
                    LibTarget.WASM_JS,
                ),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-09-16",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            repositoryUrl = "https://github.com/CharlieTap/chasm",
            notes = "KMP Wasm runtime targeting Wasm 3.0 minus Memory64 and vector instructions; GC, tail calls, typed function references, exceptions; Gradle plugin generates typesafe interfaces; JS targets delegate to the host VM. Chosen where KMP targets are required.",
            risks =
                listOf(
                    "Interpreter performance below Chicory AOT / native runtimes",
                    "No Memory64, no SIMD: policy must reject such modules (WasmValidator does)",
                    "2.0 was a breaking release; pin and re-audit on upgrade",
                ),
        )

    val KWASM =
        LibraryDescriptor(
            id = "kwasm",
            displayName = "kwasm (Heapy)",
            role = LibraryRole.WASM_RUNTIME,
            group = "io.heapy.kwasm",
            artifact = "kwasm-core",
            version = SemVer(0, 1, 0, listOf("SNAPSHOT")),
            license = LicenseExpression.Single(License.APACHE_2),
            targets = targets(LibTarget.JVM, LibTarget.IOS_ARM64, LibTarget.MACOS_ARM64, LibTarget.LINUX_X64),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-07-18",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            repositoryUrl = "https://github.com/Heapy/kwasm",
            notes = "Rejected for now: experimental 0.1.0-SNAPSHOT, unpublished, no complete Wasm 3.0 conformance claim, independent security review open. Interesting native-suspension design; re-audit at first stable release.",
            risks = listOf("Unpublished snapshot", "Security review open"),
        )

    val COIL =
        LibraryDescriptor(
            id = "coil",
            displayName = "Coil 3",
            role = LibraryRole.IMAGE_LOADER,
            group = "io.coil-kt.coil3",
            artifact = "coil-compose",
            version = SemVer(3, 7, 0),
            license = LicenseExpression.Single(License.APACHE_2),
            targets = CMP_TARGETS,
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-12-08",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            transitiveDeps =
                listOf(
                    "org.jetbrains.kotlinx:kotlinx-coroutines-core",
                    "com.squareup.okio:okio",
                ),
            repositoryUrl = "https://github.com/coil-kt/coil",
            notes = "KMP image loading for UI surfaces; network stack pluggable (OkHttp/Ktor); SVG multiplatform, GIF/video Android-only. Render-factory decode stays behind ImageDecoder for determinism.",
            risks =
                listOf(
                    "UI-lifecycle oriented; not a frame-exact render decoder",
                    "Android minSdk 23",
                ),
        )

    val HARFBUZZ_KMP =
        LibraryDescriptor(
            id = "harfbuzz-kmp",
            displayName = "harfbuzz-kmp (Enaium)",
            role = LibraryRole.FONT_SHAPER,
            group = "cn.enaium.harfbuzz",
            artifact = "harfbuzz-kmp",
            version = SemVer(1, 0, 0, listOf("fixed", "15", "2", "0")),
            license = LicenseExpression.Single(License.UNKNOWN.copy(spdxId = "LicenseRef-Unverified")),
            targets =
                targets(
                    LibTarget.JVM,
                    LibTarget.ANDROID,
                    LibTarget.IOS_ARM64,
                    LibTarget.MACOS_ARM64,
                    LibTarget.LINUX_X64,
                    LibTarget.MINGW_X64,
                    LibTarget.JS,
                    LibTarget.WASM_JS,
                    LibTarget.ANDROID_NATIVE_ARM64,
                ),
            maintenance = MaintenanceStatus.ACTIVE,
            lastReleaseIso = "2026-12-13",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = true,
            repositoryUrl = "https://github.com/Enaium/harfbuzz-kmp",
            notes = "Real HarfBuzz 15.2.0 shaping for KMP (JNI on JVM/Android, embedded native, Emscripten on web). Optional backend behind TextShaper only: project created 2026-12-13, license not verified from Maven metadata, klibs locked to Kotlin 2.4.21. Verify license + survive releases before depending on it.",
            risks =
                listOf(
                    "Brand new (Dec 2026), single maintainer",
                    "License unverified in this investigation",
                    "Kotlin/Native version lockstep (IrLinkageError on mismatch)",
                ),
        )

    val KORAU =
        LibraryDescriptor(
            id = "korau",
            displayName = "korau (KorGE)",
            role = LibraryRole.AUDIO_CODEC,
            group = "com.soywiz.korlibs.korau",
            artifact = "korau",
            version = SemVer(4, 0, 10),
            license = LicenseExpression.Single(License.MIT),
            targets =
                targets(
                    LibTarget.JVM,
                    LibTarget.ANDROID,
                    LibTarget.IOS_ARM64,
                    LibTarget.MACOS_ARM64,
                    LibTarget.LINUX_X64,
                    LibTarget.JS,
                ),
            maintenance = MaintenanceStatus.DORMANT,
            lastReleaseIso = "2023-08-01",
            investigatedOnIso = INVESTIGATED_ON,
            approxSizeKb = null,
            nativeCode = false,
            repositoryUrl = "https://github.com/korlibs/korge-next",
            notes = "Rejected: last release Aug 2023. Library exists but is not a good option; PCM/WAV owned here, compressed decode via platform/FFmpeg backend.",
            risks = listOf("Dormant since 2023"),
        )

    val ALL: List<LibraryDescriptor> =
        listOf(
            COMPOTTIE,
            COMPOTTIE_LITE,
            LOTTIE_ANDROID,
            QUICKJS_KT,
            ZIPLINE,
            CHICORY,
            CHASM,
            KWASM,
            COIL,
            HARFBUZZ_KMP,
            KORAU,
        )

    /** The chosen primary per role (documented decision, not computed). */
    val CHOSEN: Map<LibraryRole, LibraryDescriptor> =
        mapOf(
            LibraryRole.LOTTIE_RENDERER to COMPOTTIE,
            LibraryRole.JS_ENGINE to QUICKJS_KT,
            LibraryRole.WASM_RUNTIME to CHICORY,
            LibraryRole.IMAGE_LOADER to COIL,
        )

    fun byId(id: String): LibraryDescriptor? = ALL.firstOrNull { it.id == id }

    fun byRole(role: LibraryRole): List<LibraryDescriptor> = ALL.filter { it.role == role }
}

// ---------------------------------------------------------------------------
// Audit
// ---------------------------------------------------------------------------

data class LibraryAuditReport(
    val findings: List<String>,
    val stale: List<String>,
    val blockers: List<String>,
) {
    val ok: Boolean get() = blockers.isEmpty()
}

object LibraryAudit {
    /**
     * Re-audit gate: investigation older than [maxAgeDays] relative to
     * [todayIso] (a parameter, never a clock) is stale; chosen
     * libraries must stay acceptable under the selector.
     */
    fun audit(
        catalog: List<LibraryDescriptor> = LibraryCatalog.ALL,
        todayIso: String,
        maxAgeDays: Int = 180,
        requiredTargets: Set<LibTarget> = VIDEO_STUDIO_TARGETS,
    ): LibraryAuditReport {
        val findings = mutableListOf<String>()
        val stale = mutableListOf<String>()
        val blockers = mutableListOf<String>()
        val today = isoToEpochDay(todayIso)
        for (library in catalog) {
            val investigated = isoToEpochDay(library.investigatedOnIso)
            if (today != null && investigated != null && today - investigated > maxAgeDays) {
                stale += "${library.id}: investigated ${library.investigatedOnIso}, ${today - investigated} days ago"
            }
            if (library.license.licenses().any { it.family == LicenseFamily.UNKNOWN }) {
                findings += "${library.id}: license unverified (${library.license.render()})"
            }
            if (!library.version.isStable) {
                findings += "${library.id}: pre-release version ${library.version}"
            }
            if (library.maintenance == MaintenanceStatus.DORMANT || library.maintenance == MaintenanceStatus.ARCHIVED) {
                findings += "${library.id}: maintenance ${library.maintenance}"
            }
        }
        for ((role, chosen) in LibraryCatalog.CHOSEN) {
            if (chosen !in catalog) continue
            val scored =
                LibrarySelector.score(
                    chosen,
                    requiredTargets = requiredTargets,
                    allowMissingTargets =
                        when (role) {
                            // JVM factory nodes run Chicory; KMP targets use Chasm.
                            LibraryRole.WASM_RUNTIME -> VIDEO_STUDIO_TARGETS - LibTarget.JVM - LibTarget.ANDROID
                            LibraryRole.LOTTIE_RENDERER, LibraryRole.IMAGE_LOADER ->
                                setOf(LibTarget.LINUX_X64, LibTarget.MINGW_X64)
                            // On wasmJs the host browser engine runs preset JS;
                            // QuickJS covers every native/JVM target.
                            LibraryRole.JS_ENGINE -> setOf(LibTarget.WASM_JS)
                            else -> emptySet()
                        },
                )
            if (!scored.acceptable) {
                blockers += "chosen $role ${chosen.id} no longer acceptable: ${scored.blockers.joinToString()}"
            }
        }
        val duplicateIds = catalog.groupBy { it.id }.filterValues { it.size > 1 }.keys
        if (duplicateIds.isNotEmpty()) blockers += "duplicate catalog ids: $duplicateIds"
        return LibraryAuditReport(findings, stale, blockers)
    }

    /** Ranking table for the doc / release notes, deterministic order. */
    fun rankingMarkdown(role: LibraryRole): String {
        val ranked = LibrarySelector.rank(LibraryCatalog.byRole(role))
        val sb = StringBuilder()
        sb.append("| Library | Version | License | Score | Verdict |\n")
        sb.append("|---|---|---|---|---|\n")
        for (scored in ranked) {
            val lib = scored.library
            sb.append("| ${lib.displayName} | ${lib.version} | ${lib.license.render()} | ")
            sb.append("%.2f".format(scored.score))
            sb.append(" | ")
            sb.append(if (scored.acceptable) "acceptable" else "blocked: ${scored.blockers.joinToString()}")
            sb.append(" |\n")
        }
        return sb.toString()
    }
}

// ---------------------------------------------------------------------------
// Gradle version catalog generation
// ---------------------------------------------------------------------------

object VersionCatalog {
    /**
     * Generates the [versions] + [libraries] TOML fragment for the
     * chosen libraries. Aliases are catalog-safe; the integrating
     * module merges this into gradle/libs.versions.toml (rootLibs is
     * Jessica's catalog and is never rewritten by this code).
     */
    fun generate(libraries: List<LibraryDescriptor>): String {
        val sb = StringBuilder()
        sb.append("# Generated by video-studio libs (#96). Do not edit by hand.\n")
        sb.append("[versions]\n")
        for (library in libraries.sortedBy { it.catalogAlias }) {
            sb.append("${library.catalogAlias} = \"${library.version}\"\n")
        }
        sb.append("\n[libraries]\n")
        for (library in libraries.sortedBy { it.catalogAlias }) {
            sb.append(
                "${library.catalogAlias} = { module = \"${library.group}:${library.artifact}\", " +
                    "version.ref = \"${library.catalogAlias}\" }\n",
            )
        }
        return sb.toString()
    }

    fun parseVersions(toml: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var inVersions = false
        for (rawLine in toml.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            when {
                line.startsWith("[") -> inVersions = line == "[versions]"
                inVersions && line.contains('=') -> {
                    val key = line.substringBefore('=').trim()
                    val value = line.substringAfter('=').trim().trim('"')
                    if (key.isNotEmpty() && value.isNotEmpty()) result[key] = value
                }
            }
        }
        return result
    }

    /** Drift between catalog pins and a versions.toml on disk. */
    fun drift(
        libraries: List<LibraryDescriptor>,
        toml: String,
    ): List<String> {
        val onDisk = parseVersions(toml)
        val problems = mutableListOf<String>()
        for (library in libraries) {
            val pinned = onDisk[library.catalogAlias]
            when {
                pinned == null -> problems += "${library.catalogAlias}: missing from versions catalog"
                pinned != library.version.toString() ->
                    problems += "${library.catalogAlias}: catalog ${library.version} != pinned $pinned"
            }
        }
        return problems
    }
}

// ---------------------------------------------------------------------------
// SBOM (CycloneDX-shaped) + license notices
// ---------------------------------------------------------------------------

object Sbom {
    fun generate(
        libraries: List<LibraryDescriptor>,
        applicationName: String,
        applicationVersion: String,
        generatedOnIso: String,
    ): JsonValue.Obj {
        val components =
            libraries.sortedBy { it.coordinate }.map { library ->
                jsonObj {
                    put("type", "library")
                    put("bom-ref", "pkg:maven/${library.group}/${library.artifact}@${library.version}")
                    put("name", library.artifact)
                    put("group", library.group)
                    put("version", library.version.toString())
                    put("purl", "pkg:maven/${library.group}/${library.artifact}@${library.version}")
                    put(
                        "licenses",
                        JsonValue.Arr(
                            library.license.licenses().sortedBy { it.spdxId }.map { license ->
                                jsonObj {
                                    put(
                                        "license",
                                        jsonObj {
                                            put("id", license.spdxId)
                                            put("name", license.name)
                                        },
                                    )
                                }
                            },
                        ),
                    )
                    if (library.repositoryUrl.isNotEmpty()) {
                        put(
                            "externalReferences",
                            JsonValue.Arr(
                                listOf(
                                    jsonObj {
                                        put("type", "vcs")
                                        put("url", library.repositoryUrl)
                                    },
                                ),
                            ),
                        )
                    }
                    put(
                        "properties",
                        JsonValue.Arr(
                            listOf(
                                jsonObj {
                                    put("name", "video-studio:role")
                                    put("value", library.role.name)
                                },
                                jsonObj {
                                    put("name", "video-studio:targets")
                                    put(
                                        "value",
                                        library.targets
                                            .map { it.gradleName }
                                            .sorted()
                                            .joinToString(","),
                                    )
                                },
                                jsonObj {
                                    put("name", "video-studio:investigated")
                                    put("value", library.investigatedOnIso)
                                },
                            ),
                        ),
                    )
                }
            }
        return jsonObj {
            put("bomFormat", "CycloneDX")
            put("specVersion", "1.5")
            put("version", 1)
            put(
                "metadata",
                jsonObj {
                    put("timestamp", "${generatedOnIso}T00:00:00Z")
                    put(
                        "component",
                        jsonObj {
                            put("type", "application")
                            put("name", applicationName)
                            put("version", applicationVersion)
                        },
                    )
                },
            )
            put("components", JsonValue.Arr(components))
        }
    }

    /** Third-party notices file content (attribution obligations). */
    fun notices(libraries: List<LibraryDescriptor>): String {
        val sb = StringBuilder()
        sb.append("Third-party software notices\n")
        sb.append("============================\n\n")
        for (library in libraries.sortedBy { it.displayName.lowercase() }) {
            sb.append("${library.displayName} ${library.version}\n")
            sb.append("  Coordinate: ${library.coordinate}\n")
            if (library.repositoryUrl.isNotEmpty()) sb.append("  Source: ${library.repositoryUrl}\n")
            sb.append("  License: ${library.license.render()}\n")
            for (license in library.license.licenses().sortedBy { it.spdxId }) {
                if (license.requiresAttribution) {
                    sb.append("  Attribution required under ${license.name}.\n")
                }
                if (license.requiresNoticeFile) {
                    sb.append("  NOTICE file must be preserved (${license.name}).\n")
                }
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    fun licenseSummary(libraries: List<LibraryDescriptor>): Map<String, Int> =
        libraries
            .flatMap { it.license.licenses() }
            .groupingBy { it.spdxId }
            .eachCount()
            .toSortedMap()
}

// ---------------------------------------------------------------------------
// Adapter wiring: real vs fake selection by capability, never by accident
// ---------------------------------------------------------------------------

enum class BackendPreference { REAL_IF_AVAILABLE, FAKE_ONLY, REAL_REQUIRED }

data class AdapterSet(
    val lottie: LottieRenderer,
    val js: JsEngine,
    val wasm: WasmRuntime,
    val image: ImageDecoder,
    val audio: AudioDecoder,
    val shaper: TextShaper,
) {
    fun healthReport(): List<AdapterHealth> =
        listOf(
            lottie.health(),
            js.health(),
            wasm.health(),
            image.health(),
            audio.health(),
            shaper.health(),
        )

    fun degradedAdapters(): List<AdapterHealth> = healthReport().filter { it.state == AdapterState.DEGRADED }

    fun allUsable(): Boolean = healthReport().all { it.usable }

    fun close() {
        listOf(lottie, js, wasm, image, audio, shaper).forEach { it.close() }
    }

    companion object {
        /** Tests/CI/offline: every backend is the deterministic fake. */
        fun fakes(
            seed: Long = 42,
            timeSeconds: Double = 0.0,
            frame: Long = 0,
        ): AdapterSet =
            AdapterSet(
                lottie = FakeLottieRenderer(),
                js = FakeJsEngine(JsStandardBindings.registry(seed, timeSeconds, frame)),
                wasm = FakeWasmRuntime(),
                image = FakeImageDecoder(),
                audio = FakeAudioDecoder(),
                shaper = FakeTextShaper(),
            )
    }
}

/**
 * Resolves which backend serves a role on a target. The integrating
 * module registers real adapters; anything unregistered falls back to
 * the fake only when policy allows it, and the fallback is reported.
 */
class AdapterResolver(
    private val preference: BackendPreference,
) {
    private val realAdapters = mutableMapOf<LibraryRole, LibraryAdapter>()

    fun registerReal(
        role: LibraryRole,
        adapter: LibraryAdapter,
    ): AdapterResolver =
        apply {
            realAdapters[role] = adapter
        }

    data class Resolution(
        val adapter: LibraryAdapter,
        val isFake: Boolean,
        val note: String,
    )

    fun resolve(
        role: LibraryRole,
        fakeFactory: () -> LibraryAdapter,
    ): LibResult<Resolution> {
        val real = realAdapters[role]
        return when {
            preference == BackendPreference.FAKE_ONLY ->
                LibResult.Ok(Resolution(fakeFactory(), true, "fake forced by preference"))
            real != null && real.health().usable ->
                LibResult.Ok(Resolution(real, false, "real adapter ${real.adapterId}"))
            preference == BackendPreference.REAL_REQUIRED ->
                LibResult.Err(LibError.NotAvailable("no usable real adapter for $role"))
            else ->
                LibResult.Ok(
                    Resolution(
                        fakeFactory(),
                        true,
                        "real adapter for $role unavailable; deterministic fake in use (degraded)",
                    ),
                )
        }
    }
}

// ---------------------------------------------------------------------------
// Zip reading (dotLottie containers, preset packs) — stored + deflate
// ---------------------------------------------------------------------------

data class ZipEntry(
    val name: String,
    val method: Int,
    val compressedSize: Int,
    val uncompressedSize: Int,
    val crc32: Long,
)

object ZipReader {
    fun listEntries(bytes: ByteArray): LibResult<List<ZipEntry>> =
        LibResult.catching {
            readCentralDirectory(bytes).map { it.first }
        }

    fun readEntry(
        bytes: ByteArray,
        name: String,
    ): LibResult<ByteArray> =
        LibResult.catching {
            val directory = readCentralDirectory(bytes)
            val (entry, localOffset) =
                directory.firstOrNull { it.first.name == name }
                    ?: libFail(LibError.InvalidInput("zip entry '$name' not found"))
            val reader = ByteReader(bytes, localOffset)
            val signature = reader.u32le()
            if (signature != 0x04034b50L) libFail(LibError.ParseFailure("bad local file header", localOffset))
            reader.skip(2) // version
            reader.skip(2) // flags
            val method = reader.u16le()
            reader.skip(4) // time/date
            reader.skip(4) // crc
            reader.skip(4) // compressed size
            reader.skip(4) // uncompressed size
            val nameLength = reader.u16le()
            val extraLength = reader.u16le()
            reader.skip(nameLength + extraLength)
            val compressed = reader.bytes(entry.compressedSize)
            val data =
                when (method) {
                    0 -> compressed
                    8 -> inflate(compressed, entry.uncompressedSize)
                    else -> libFail(LibError.Unsupported("zip compression method $method", "zip"))
                }
            if (data.size != entry.uncompressedSize) {
                libFail(LibError.ParseFailure("zip entry size ${data.size} != ${entry.uncompressedSize}", localOffset))
            }
            val crc = Deterministic.crc32(data).toLong() and 0xFFFFFFFFL
            if (crc != entry.crc32) {
                libFail(LibError.ParseFailure("zip entry '$name' CRC mismatch", localOffset))
            }
            data
        }

    private fun readCentralDirectory(bytes: ByteArray): List<Pair<ZipEntry, Int>> {
        // End of central directory record: scan backwards for signature.
        var eocd = -1
        val minPos = maxOf(0, bytes.size - 22 - 65_536)
        for (pos in bytes.size - 22 downTo minPos) {
            if (ByteReader(bytes, pos).u32le() == 0x06054b50L) {
                eocd = pos
                break
            }
        }
        if (eocd < 0) libFail(LibError.ParseFailure("zip end-of-central-directory not found", bytes.size))
        val eocdReader = ByteReader(bytes, eocd)
        eocdReader.skip(4)
        eocdReader.skip(4) // disk numbers
        eocdReader.skip(2) // entries this disk
        val totalEntries = eocdReader.u16le()
        eocdReader.skip(4) // directory size
        val directoryOffset = eocdReader.u32le().toInt()
        val reader = ByteReader(bytes, directoryOffset)
        val entries = mutableListOf<Pair<ZipEntry, Int>>()
        repeat(totalEntries) {
            val signature = reader.u32le()
            if (signature != 0x02014b50L) {
                libFail(LibError.ParseFailure("bad central directory entry", reader.pos))
            }
            reader.skip(6) // versions + flags
            val method = reader.u16le()
            reader.skip(4) // time/date
            val crc = reader.u32le()
            val compressedSize = reader.u32le().toInt()
            val uncompressedSize = reader.u32le().toInt()
            val nameLength = reader.u16le()
            val extraLength = reader.u16le()
            val commentLength = reader.u16le()
            reader.skip(8) // disk, internal/external attrs
            val localOffset = reader.u32le().toInt()
            val name = reader.bytes(nameLength).decodeToString()
            reader.skip(extraLength + commentLength)
            // Zip-slip guard: entries must stay inside the container root.
            if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                libFail(LibError.SandboxViolation("unsafe zip entry name '$name'", "zip-slip"))
            }
            entries += ZipEntry(name, method, compressedSize, uncompressedSize, crc) to localOffset
        }
        return entries
    }

    private fun inflate(
        compressed: ByteArray,
        expectedSize: Int,
    ): ByteArray {
        val inflater = java.util.zip.Inflater(true)
        try {
            inflater.setInput(compressed)
            val out = ByteArray(expectedSize)
            var total = 0
            while (!inflater.finished() && total < expectedSize) {
                val read = inflater.inflate(out, total, expectedSize - total)
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                total += read
            }
            return out.copyOf(total)
        } catch (e: java.util.zip.DataFormatException) {
            libFail(LibError.ParseFailure("deflate stream corrupt: ${e.message}", 0))
        } finally {
            inflater.end()
        }
    }
}

/** Loads a .lottie container through the zip reader + manifest contract. */
object DotLottieLoader {
    data class Loaded(
        val manifest: DotLottieManifest,
        val compositions: Map<String, LottieComposition>,
        val imageEntries: List<String>,
    )

    fun load(bytes: ByteArray): LibResult<Loaded> {
        val manifestBytes = ZipReader.readEntry(bytes, "manifest.json")
        return manifestBytes.flatMap { manifestRaw ->
            DotLottie.parseManifest(manifestRaw.decodeToString()).flatMap { manifest ->
                val compositions = linkedMapOf<String, LottieComposition>()
                var failure: LibError? = null
                for (animation in manifest.animations) {
                    val path = DotLottie.animationPath(animation.id)
                    when (val entry = ZipReader.readEntry(bytes, path)) {
                        is LibResult.Ok ->
                            when (val parsed = LottieParser.parse(entry.value.decodeToString())) {
                                is LibResult.Ok -> compositions[animation.id] = parsed.value
                                is LibResult.Err -> failure = parsed.error
                            }
                        is LibResult.Err -> failure = entry.error
                    }
                    if (failure != null) break
                }
                if (failure != null) {
                    LibResult.Err(failure)
                } else {
                    val images =
                        ZipReader
                            .listEntries(bytes)
                            .valueOrNull()
                            ?.map { it.name }
                            ?.filter { it.startsWith("images/") }
                            ?: emptyList()
                    LibResult.Ok(Loaded(manifest, compositions, images))
                }
            }
        }
    }
}
