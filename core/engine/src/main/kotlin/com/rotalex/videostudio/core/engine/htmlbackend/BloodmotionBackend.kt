package com.rotalex.videostudio.core.engine.htmlbackend

import com.rotalex.videostudio.core.engine.mcp.JsonValue
import com.rotalex.videostudio.core.engine.mcp.JsonWriter
import com.rotalex.videostudio.core.engine.mcp.Sha256
import com.rotalex.videostudio.core.engine.mcp.jsonObjOf
import com.rotalex.videostudio.core.engine.mcp.parseJson

/**
 * Bloodmotion CLI integration contract (idea 58).
 *
 * The engine never shells out implicitly: it builds an [InvocationPlan]
 * (argv, environment, input files, expected outputs) that the host executes
 * after verifying the binary pin. The pin is a SHA-256 of the executable, so
 * a swapped or updated binary fails closed instead of silently changing
 * render output. Output parsing is tolerant about extra log lines but strict
 * about the machine-readable summary the plan requests.
 */

/** Pinned Bloodmotion binary identity. */
public data class BloodmotionPin(
    public val version: String,
    public val sha256: String,
    public val platform: String,
) {
    init {
        require(version.isNotBlank()) { "pin version must not be blank" }
        require(Sha256.isDigestHex(sha256)) { "pin sha256 must be 64 hex chars" }
        require(platform.isNotBlank()) { "pin platform must not be blank" }
    }

    /** Verifies raw binary bytes against the pin (constant-time compare). */
    public fun verify(binaryBytes: ByteArray): PinVerification {
        val actual = Sha256.hex(binaryBytes)
        return if (Sha256.constantTimeEquals(actual.lowercase(), sha256.lowercase())) {
            PinVerification.Match
        } else {
            PinVerification.Mismatch(expected = sha256.lowercase(), actual = actual)
        }
    }

    /** Verifies a precomputed digest (e.g. from a package manifest). */
    public fun verifyDigest(digestHex: String): PinVerification {
        if (!Sha256.isDigestHex(digestHex)) {
            return PinVerification.Mismatch(expected = sha256.lowercase(), actual = digestHex)
        }
        return if (Sha256.constantTimeEquals(digestHex.lowercase(), sha256.lowercase())) {
            PinVerification.Match
        } else {
            PinVerification.Mismatch(expected = sha256.lowercase(), actual = digestHex.lowercase())
        }
    }

    /** JSON form stored beside the workspace configuration. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "version" to JsonValue.Str(version),
            "sha256" to JsonValue.Str(sha256.lowercase()),
            "platform" to JsonValue.Str(platform),
        )

    public companion object {
        /** Parses a pin from JSON; throws [IllegalArgumentException] when malformed. */
        public fun fromJson(value: JsonValue): BloodmotionPin {
            val obj =
                value as? JsonValue.Obj
                    ?: throw IllegalArgumentException("pin must be a JSON object")
            val version =
                obj["version"]?.asStringOrNull()
                    ?: throw IllegalArgumentException("pin.version must be a string")
            val sha256 =
                obj["sha256"]?.asStringOrNull()
                    ?: throw IllegalArgumentException("pin.sha256 must be a string")
            val platform =
                obj["platform"]?.asStringOrNull()
                    ?: throw IllegalArgumentException("pin.platform must be a string")
            return BloodmotionPin(version, sha256, platform)
        }

        /** Builds a pin by hashing the binary bytes at install time. */
        public fun ofBinary(
            version: String,
            platform: String,
            binaryBytes: ByteArray,
        ): BloodmotionPin = BloodmotionPin(version, Sha256.hex(binaryBytes), platform)
    }
}

/** Outcome of pin verification. */
public sealed interface PinVerification {
    /** Binary matches the pin. */
    public data object Match : PinVerification

    /** Binary does not match; rendering must not proceed. */
    public data class Mismatch(
        public val expected: String,
        public val actual: String,
    ) : PinVerification {
        /** Operator-facing explanation. */
        public fun describe(): String =
            "Bloodmotion binary hash mismatch: pinned $expected but found $actual. " +
                "Refusing to render; re-pin explicitly after verifying the new binary."
    }
}

/** Render parameters shared by plan building and cache keys. */
public data class HtmlRenderRequest(
    public val scene: HtmlScene,
    public val outputFileName: String,
    public val crf: Int = 18,
    public val preset: String = "medium",
    public val audioFileName: String? = null,
    public val workers: Int = 1,
) {
    init {
        require(
            outputFileName.isNotBlank() &&
                !outputFileName.contains("/") &&
                !outputFileName.contains("\\") &&
                !outputFileName.contains(".."),
        ) { "outputFileName must be a plain file name: '$outputFileName'" }
        require(outputFileName.endsWith(".mp4")) { "output must be .mp4: '$outputFileName'" }
        require(crf in 0..51) { "crf out of range: $crf" }
        require(preset in PRESETS) { "unknown preset '$preset' (allowed: $PRESETS)" }
        require(workers in 1..64) { "workers out of range: $workers" }
        if (audioFileName != null) {
            require(!audioFileName.contains("/") && !audioFileName.contains("..")) {
                "audioFileName must be a plain file name"
            }
        }
    }

    public companion object {
        /** x264-style presets accepted by the backend. */
        public val PRESETS: Set<String> =
            setOf(
                "ultrafast",
                "superfast",
                "veryfast",
                "faster",
                "fast",
                "medium",
                "slow",
                "slower",
                "veryslow",
            )
    }
}

/** One file the host must materialize before running the plan. */
public data class PlannedFile(
    public val relativePath: String,
    public val contentSha256: String,
    public val byteSize: Int,
)

/**
 * Complete, inspectable invocation plan. The host executes [argv] with
 * [environment] inside the job directory after writing the generated HTML to
 * [inputHtmlPath]; nothing in the plan references absolute host paths except
 * the pinned binary path the host itself supplies.
 */
public data class InvocationPlan(
    public val argv: List<String>,
    public val environment: Map<String, String>,
    public val inputHtmlPath: String,
    public val outputPath: String,
    public val files: List<PlannedFile>,
    public val cacheKey: String,
    public val expectedFrames: Long,
    public val timeoutSeconds: Long,
) {
    /** Shell-quoted rendering for logs (never for execution; argv is authoritative). */
    public fun describeCommand(): String =
        argv.joinToString(" ") { arg ->
            if (arg.all { it.isLetterOrDigit() || it in "-_./=:" }) {
                arg
            } else {
                "'" + arg.replace("'", "'\\''") + "'"
            }
        }

    /** JSON form for job records and the MCP `render_plan` tool. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "argv" to JsonValue.Arr(argv.map { JsonValue.Str(it) }),
            "environment" to
                JsonValue.Obj(
                    LinkedHashMap(environment.mapValues { JsonValue.Str(it.value) }),
                ),
            "inputHtmlPath" to JsonValue.Str(inputHtmlPath),
            "outputPath" to JsonValue.Str(outputPath),
            "files" to
                JsonValue.Arr(
                    files.map { file ->
                        jsonObjOf(
                            "relativePath" to JsonValue.Str(file.relativePath),
                            "contentSha256" to JsonValue.Str(file.contentSha256),
                            "byteSize" to JsonValue.Num.of(file.byteSize),
                        )
                    },
                ),
            "cacheKey" to JsonValue.Str(cacheKey),
            "expectedFrames" to JsonValue.Num.of(expectedFrames),
            "timeoutSeconds" to JsonValue.Num.of(timeoutSeconds),
        )
}

/** Builds invocation plans and cache keys for the HTML backend. */
public object BloodmotionPlanner {
    /** Directory (relative to the job dir) holding generated inputs. */
    public const val INPUT_DIR: String = "input"

    /** Directory (relative to the job dir) receiving outputs. */
    public const val OUTPUT_DIR: String = "output"

    /**
     * Cache key covering everything that can change output bytes: scene,
     * generator version, binary pin, encode parameters. Identical keys must
     * produce identical videos; that is the backend's core promise.
     */
    public fun cacheKey(
        request: HtmlRenderRequest,
        pin: BloodmotionPin,
    ): String {
        val scene = request.scene
        val material =
            buildString {
                append("htmlbackend-cache-v1|")
                append("generator=").append(HtmlGenerator.GENERATOR_VERSION).append('|')
                append("scene=").append(HtmlGenerator.sceneHash(scene)).append('|')
                append("binary=")
                    .append(pin.version)
                    .append(':')
                    .append(pin.sha256.lowercase())
                    .append('|')
                append("size=")
                    .append(scene.width)
                    .append('x')
                    .append(scene.height)
                    .append('|')
                append("fps=").append(HtmlGenerator.num(scene.fps)).append('|')
                append("duration=").append(HtmlGenerator.num(scene.durationSeconds)).append('|')
                append("crf=").append(request.crf).append('|')
                append("preset=").append(request.preset).append('|')
                append("audio=").append(request.audioFileName ?: "-")
            }
        return Sha256.hex(material)
    }

    /** Builds the full plan for [request] under binary [pin] at [binaryPath]. */
    public fun plan(
        request: HtmlRenderRequest,
        pin: BloodmotionPin,
        binaryPath: String,
    ): InvocationPlan {
        require(binaryPath.isNotBlank()) { "binaryPath must not be blank" }
        val generated = HtmlGenerator.generate(request.scene)
        val inputHtmlPath = "$INPUT_DIR/composition.html"
        val outputPath = "$OUTPUT_DIR/${request.outputFileName}"
        val argv =
            buildList {
                add(binaryPath)
                add("render")
                add("--input")
                add(inputHtmlPath)
                add("--output")
                add(outputPath)
                add("--width")
                add(request.scene.width.toString())
                add("--height")
                add(request.scene.height.toString())
                add("--fps")
                add(HtmlGenerator.num(request.scene.fps))
                add("--duration")
                add(HtmlGenerator.num(request.scene.durationSeconds))
                add("--crf")
                add(request.crf.toString())
                add("--preset")
                add(request.preset)
                add("--workers")
                add(request.workers.toString())
                if (request.audioFileName != null) {
                    add("--audio")
                    add("$INPUT_DIR/${request.audioFileName}")
                }
                add("--json-summary")
            }
        val environment =
            linkedMapOf(
                "BLOODMOTION_TELEMETRY" to "off",
                "BLOODMOTION_DETERMINISTIC" to "1",
                "TZ" to "UTC",
                "LANG" to "C.UTF-8",
            )
        val timeout = estimateTimeoutSeconds(request)
        return InvocationPlan(
            argv = argv,
            environment = environment,
            inputHtmlPath = inputHtmlPath,
            outputPath = outputPath,
            files =
                listOf(
                    PlannedFile(inputHtmlPath, generated.sha256, generated.byteSize),
                ),
            cacheKey = cacheKey(request, pin),
            expectedFrames = request.scene.totalFrames,
            timeoutSeconds = timeout,
        )
    }

    /**
     * Generous timeout model: 20 s startup plus 0.5 s per megapixel-frame,
     * divided by workers, capped at one hour. A timeout is a failure signal,
     * not a scheduling promise.
     */
    public fun estimateTimeoutSeconds(request: HtmlRenderRequest): Long {
        val megapixelFrames =
            request.scene.totalFrames.toDouble() *
                request.scene.width * request.scene.height / 1_000_000.0
        val seconds = 20.0 + megapixelFrames * 0.5 / request.workers
        return seconds.toLong().coerceIn(30, 3600)
    }
}

/** Parsed machine-readable summary emitted by the CLI (`--json-summary`). */
public data class BloodmotionSummary(
    public val ok: Boolean,
    public val framesRendered: Long,
    public val width: Int,
    public val height: Int,
    public val fps: Double,
    public val durationSeconds: Double,
    public val outputBytes: Long,
    public val cacheHit: Boolean,
    public val warnings: List<String>,
    public val error: String?,
) {
    /** JSON form for job records. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "ok" to JsonValue.Bool(ok),
            "framesRendered" to JsonValue.Num.of(framesRendered),
            "width" to JsonValue.Num.of(width),
            "height" to JsonValue.Num.of(height),
            "fps" to JsonValue.Num(fps),
            "durationSeconds" to JsonValue.Num(durationSeconds),
            "outputBytes" to JsonValue.Num.of(outputBytes),
            "cacheHit" to JsonValue.Bool(cacheHit),
            "warnings" to JsonValue.Arr(warnings.map { JsonValue.Str(it) }),
            "error" to
                com.rotalex.videostudio.core.engine.mcp
                    .jsonStrOrNull(error),
        )
}

/** Outcome of parsing CLI output. */
public sealed interface SummaryParseResult {
    /** Summary found and structurally valid. */
    public data class Parsed(
        public val summary: BloodmotionSummary,
    ) : SummaryParseResult

    /** No usable summary; [reason] explains what was missing. */
    public data class Failed(
        public val reason: String,
    ) : SummaryParseResult
}

/**
 * Parses Bloodmotion stdout. The summary is the last JSON object line in the
 * output (progress logs may precede it). Unknown fields are ignored so newer
 * binaries stay compatible; missing required fields fail.
 */
public object BloodmotionOutputParser {
    /** Parses [stdout] into a summary. */
    public fun parse(stdout: String): SummaryParseResult {
        val candidate =
            stdout
                .lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("{") && it.endsWith("}") }
                .lastOrNull()
                ?: return SummaryParseResult.Failed("no JSON summary line in CLI output")
        val parsed =
            try {
                parseJson(candidate)
            } catch (e: Exception) {
                return SummaryParseResult.Failed("summary line is not valid JSON: ${e.message}")
            }
        val obj =
            parsed as? JsonValue.Obj
                ?: return SummaryParseResult.Failed("summary is not a JSON object")
        return try {
            SummaryParseResult.Parsed(readSummary(obj))
        } catch (e: IllegalArgumentException) {
            SummaryParseResult.Failed(e.message ?: "invalid summary")
        }
    }

    private fun readSummary(obj: JsonValue.Obj): BloodmotionSummary {
        fun required(name: String): JsonValue = obj[name] ?: throw IllegalArgumentException("summary missing '$name'")

        fun longField(name: String): Long =
            (required(name) as? JsonValue.Num)?.asLongOrNull()
                ?: throw IllegalArgumentException("summary '$name' must be an integer")

        fun intField(name: String): Int =
            (required(name) as? JsonValue.Num)?.asIntOrNull()
                ?: throw IllegalArgumentException("summary '$name' must be an integer")

        fun doubleField(name: String): Double =
            (required(name) as? JsonValue.Num)?.value
                ?: throw IllegalArgumentException("summary '$name' must be a number")
        val ok =
            required("ok").asBooleanOrNull()
                ?: throw IllegalArgumentException("summary 'ok' must be a boolean")
        val warnings =
            (obj["warnings"] as? JsonValue.Arr)
                ?.items
                ?.mapNotNull { it.asStringOrNull() } ?: emptyList()
        return BloodmotionSummary(
            ok = ok,
            framesRendered = longField("framesRendered"),
            width = intField("width"),
            height = intField("height"),
            fps = doubleField("fps"),
            durationSeconds = doubleField("durationSeconds"),
            outputBytes = longField("outputBytes"),
            cacheHit = obj["cacheHit"]?.asBooleanOrNull() ?: false,
            warnings = warnings,
            error = obj["error"]?.asStringOrNull(),
        )
    }

    /** Extracts the last `error:`-style line for failure reports. */
    public fun lastErrorLine(output: String): String? =
        output
            .lineSequence()
            .map { it.trim() }
            .lastOrNull { it.startsWith("error", ignoreCase = true) }
}

/** One check result line, mirroring the engine's QA reporting shape. */
public data class BackendCheck(
    public val name: String,
    public val passed: Boolean,
    public val detail: String,
)

/**
 * Post-render verification: compares the CLI summary against the plan that
 * produced it. Every mismatch is a named failed check, never a bare boolean,
 * so operators see exactly which invariant broke.
 */
public object BloodmotionChecker {
    /** Runs all checks for [plan]/[request] against [summary] and the process exit code. */
    public fun check(
        request: HtmlRenderRequest,
        plan: InvocationPlan,
        summary: BloodmotionSummary?,
        exitCode: Int,
    ): List<BackendCheck> =
        buildList {
            add(
                BackendCheck(
                    "exit-code",
                    exitCode == 0,
                    "exit code $exitCode",
                ),
            )
            if (summary == null) {
                add(BackendCheck("summary-present", false, "no parseable JSON summary"))
                return@buildList
            }
            add(BackendCheck("summary-present", true, "summary parsed"))
            add(
                BackendCheck(
                    "summary-ok",
                    summary.ok,
                    summary.error ?: "ok=${summary.ok}",
                ),
            )
            add(
                BackendCheck(
                    "frames",
                    summary.framesRendered == plan.expectedFrames,
                    "rendered ${summary.framesRendered}, expected ${plan.expectedFrames}",
                ),
            )
            add(
                BackendCheck(
                    "size",
                    summary.width == request.scene.width && summary.height == request.scene.height,
                    "rendered ${summary.width}x${summary.height}, " +
                        "expected ${request.scene.width}x${request.scene.height}",
                ),
            )
            add(
                BackendCheck(
                    "fps",
                    Math.abs(summary.fps - request.scene.fps) < 0.001,
                    "rendered fps ${summary.fps}, expected ${request.scene.fps}",
                ),
            )
            add(
                BackendCheck(
                    "duration",
                    Math.abs(summary.durationSeconds - request.scene.durationSeconds) <=
                        1.0 / request.scene.fps + 0.001,
                    "rendered ${summary.durationSeconds}s, expected ${request.scene.durationSeconds}s",
                ),
            )
            add(
                BackendCheck(
                    "output-nonempty",
                    summary.outputBytes > 0,
                    "output ${summary.outputBytes} bytes",
                ),
            )
        }

    /** True when every check passed. */
    public fun allPassed(checks: List<BackendCheck>): Boolean = checks.all { it.passed }

    /** Compact JSON report of a check run. */
    public fun reportJson(checks: List<BackendCheck>): String =
        JsonWriter.write(
            jsonObjOf(
                "passed" to JsonValue.Bool(allPassed(checks)),
                "checks" to
                    JsonValue.Arr(
                        checks.map { check ->
                            jsonObjOf(
                                "name" to JsonValue.Str(check.name),
                                "passed" to JsonValue.Bool(check.passed),
                                "detail" to JsonValue.Str(check.detail),
                            )
                        },
                    ),
            ),
            pretty = true,
        )
}
