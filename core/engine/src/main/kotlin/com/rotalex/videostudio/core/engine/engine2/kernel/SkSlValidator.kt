package com.rotalex.videostudio.core.engine.engine2.kernel

/**
 * SkSL subset validator.
 *
 * Before a shader reaches a GPU (or a JNI bridge), it is checked against
 * the engine's allowed SkSL subset: deterministic (no derivatives of
 * time, no texture feedback), bounded loops, declared uniforms only, and
 * a `main` returning half4. This is a lexer + structural checker, not a
 * full compiler — Skia remains the authority at runtime — but it catches
 * the contract violations that would break determinism or portability,
 * and it runs identically in CI without a GPU.
 */

enum class UniformType(
    val code: String,
) {
    FLOAT("float"),
    FLOAT2("float2"),
    FLOAT3("float3"),
    FLOAT4("float4"),
    INT("int"),
    BOOL("bool"),
    MAT3("float3x3"),
    MAT4("float4x4"),
    SHADER("shader"),
    ;

    companion object {
        fun fromCode(code: String): UniformType? = entries.firstOrNull { it.code == code }
    }
}

data class UniformDecl(
    val name: String,
    val type: UniformType,
    val arraySize: Int = 0,
) {
    val isArray: Boolean get() = arraySize > 0
}

data class SkSlProblem(
    val line: Int,
    val code: String,
    val message: String,
) {
    override fun toString(): String = "line $line [$code] $message"
}

data class SkSlReport(
    val uniforms: List<UniformDecl>,
    val functions: List<String>,
    val problems: List<SkSlProblem>,
    val lineCount: Int,
) {
    val isValid: Boolean get() = problems.isEmpty()

    fun render(): String =
        buildString {
            appendLine("sksl lines=$lineCount uniforms=${uniforms.size} functions=$functions valid=$isValid")
            uniforms.forEach { appendLine("  uniform ${it.type.code} ${it.name}" + if (it.isArray) "[${it.arraySize}]" else "") }
            problems.forEach { appendLine("  $it") }
        }
}

object SkSlValidator {
    private val forbidden =
        mapOf(
            "dFdx" to "derivatives are not deterministic across GPUs",
            "dFdy" to "derivatives are not deterministic across GPUs",
            "fwidth" to "derivatives are not deterministic across GPUs",
            "texture" to "raw texture() bypasses the engine sampler contract; use child shaders",
            "gl_FragColor" to "GLSL-ism; SkSL main returns half4",
            "gl_Position" to "vertex output not available in fragment SkSL",
            "discard" to "discard breaks tile determinism accounting",
            "while" to "unbounded loops are forbidden; use bounded for",
            "do" to "unbounded loops are forbidden; use bounded for",
        )

    private val uniformPattern =
        Regex(
            """^\s*uniform\s+(float|float2|float3|float4|int|bool|float3x3|float4x4|shader)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?:\[\s*(\d+)\s*\])?\s*;""",
        )
    private val functionPattern =
        Regex("""^\s*(half4|float4|float|float2|float3|int|bool|void)\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
    private val forPattern = Regex("""\bfor\s*\(\s*(?:int|float)\s+\w+\s*=\s*[^;]+;\s*\w+\s*(?:<|<=)\s*(\d+)\s*;""")

    const val MAX_LOOP_ITERATIONS = 1024
    const val MAX_UNIFORMS = 64
    const val MAX_LINES = 2000

    fun validate(source: String): SkSlReport {
        val problems = mutableListOf<SkSlProblem>()
        val uniforms = mutableListOf<UniformDecl>()
        val functions = mutableListOf<String>()
        val lines = source.lines()
        if (lines.size > MAX_LINES) {
            problems += SkSlProblem(0, "too_large", "shader has ${lines.size} lines, max $MAX_LINES")
        }
        var braceDepth = 0
        var sawMain = false
        var inBlockComment = false
        lines.forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            var line = rawLine
            // Strip comments (block comments may span lines).
            if (inBlockComment) {
                val end = line.indexOf("*/")
                if (end < 0) return@forEachIndexed
                line = line.substring(end + 2)
                inBlockComment = false
            }
            val blockStart = line.indexOf("/*")
            if (blockStart >= 0) {
                val blockEnd = line.indexOf("*/", blockStart + 2)
                line =
                    if (blockEnd >= 0) {
                        line.removeRange(blockStart, blockEnd + 2)
                    } else {
                        inBlockComment = true
                        line.substring(0, blockStart)
                    }
            }
            val commentAt = line.indexOf("//")
            if (commentAt >= 0) line = line.substring(0, commentAt)
            if (line.isBlank()) return@forEachIndexed

            braceDepth += line.count { it == '{' } - line.count { it == '}' }
            if (braceDepth < 0) {
                problems += SkSlProblem(lineNo, "braces", "unbalanced closing brace")
                braceDepth = 0
            }

            uniformPattern.find(line)?.let { match ->
                val type = UniformType.fromCode(match.groupValues[1])!!
                val name = match.groupValues[2]
                val arraySize = match.groupValues[3].toIntOrNull() ?: 0
                if (uniforms.any { it.name == name }) {
                    problems += SkSlProblem(lineNo, "duplicate_uniform", "uniform '$name' declared twice")
                }
                if (arraySize > 256) {
                    problems += SkSlProblem(lineNo, "uniform_array", "uniform array '$name' too large: $arraySize")
                }
                uniforms += UniformDecl(name, type, arraySize)
            }
            if (line.contains("uniform") && uniformPattern.find(line) == null) {
                problems += SkSlProblem(lineNo, "uniform_syntax", "malformed uniform declaration")
            }

            functionPattern.find(line)?.let { match ->
                val name = match.groupValues[2]
                functions += name
                if (name == "main") {
                    sawMain = true
                    if (match.groupValues[1] != "half4") {
                        problems += SkSlProblem(lineNo, "main_signature", "main must return half4")
                    }
                }
            }

            for ((token, reason) in forbidden) {
                if (Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(line)) {
                    problems += SkSlProblem(lineNo, "forbidden_$token", reason)
                }
            }

            if (Regex("""\bfor\s*\(""").containsMatchIn(line)) {
                val bound =
                    forPattern
                        .find(line)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                if (bound == null) {
                    problems += SkSlProblem(lineNo, "loop_bound", "for loop must have a literal bound")
                } else if (bound > MAX_LOOP_ITERATIONS) {
                    problems += SkSlProblem(lineNo, "loop_bound", "loop bound $bound exceeds $MAX_LOOP_ITERATIONS")
                }
            }

            if (Regex("""\buniform\s+float\s+uTime\b""").containsMatchIn(line) ||
                Regex("""\buniform\s+float\s+time\b""").containsMatchIn(line)
            ) {
                // Time must arrive as frame-derived uniform with an explicit
                // name so determinism audits can find it.
                problems +=
                    SkSlProblem(
                        lineNo,
                        "time_uniform",
                        "name time uniforms uFrameTime (frame-derived), not wall-clock style names",
                    )
            }
        }
        if (inBlockComment) problems += SkSlProblem(lines.size, "comment", "unterminated block comment")
        if (braceDepth != 0) problems += SkSlProblem(lines.size, "braces", "unbalanced braces at end of shader")
        if (!sawMain) problems += SkSlProblem(0, "missing_main", "shader has no half4 main(...)")
        if (uniforms.size > MAX_UNIFORMS) {
            problems += SkSlProblem(0, "too_many_uniforms", "${uniforms.size} uniforms, max $MAX_UNIFORMS")
        }
        // Uniforms declared but never used usually mean a binding mismatch.
        val body = source
        for (uniform in uniforms) {
            val uses = Regex("""\b${Regex.escape(uniform.name)}\b""").findAll(body).count()
            if (uses < 2) {
                problems += SkSlProblem(0, "unused_uniform", "uniform '${uniform.name}' declared but never used")
            }
        }
        return SkSlReport(uniforms, functions, problems, lines.size)
    }

    /**
     * Check that a host-side uniform binding map exactly matches the
     * shader's declarations: no missing, no extras, no type mismatches.
     */
    fun checkBindings(
        report: SkSlReport,
        bindings: Map<String, UniformType>,
    ): List<SkSlProblem> {
        val problems = mutableListOf<SkSlProblem>()
        for (uniform in report.uniforms) {
            val bound = bindings[uniform.name]
            if (bound == null) {
                problems += SkSlProblem(0, "unbound_uniform", "uniform '${uniform.name}' has no host binding")
            } else if (bound != uniform.type) {
                problems +=
                    SkSlProblem(
                        0,
                        "uniform_type",
                        "uniform '${uniform.name}' declared ${uniform.type.code} but bound as ${bound.code}",
                    )
            }
        }
        for (name in bindings.keys) {
            if (report.uniforms.none { it.name == name }) {
                problems += SkSlProblem(0, "extra_binding", "binding '$name' has no shader uniform")
            }
        }
        return problems
    }
}

/**
 * JNI bridge contract model: the native side is described, not loaded,
 * here. A bridge may only be used after the kernel gate adopts it; the
 * descriptor pins symbol names and buffer ownership so integration cannot
 * drift from what was profiled.
 */
data class JniBridgeSpec(
    val kernelIdentity: String,
    val libraryName: String,
    val symbol: String,
    val inputOwnership: Ownership,
    val outputOwnership: Ownership,
    val threadSafe: Boolean,
) {
    enum class Ownership { CALLER_OWNS, CALLEE_OWNS, SHARED_READONLY }

    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (!libraryName.matches(Regex("[a-z0-9_-]+"))) problems += "libraryName must be a plain soname stem"
        if (!symbol.startsWith("Java_")) problems += "symbol must be a JNI mangled name"
        if (inputOwnership == Ownership.CALLEE_OWNS) problems += "callee-owned input risks use-after-free"
        return problems
    }
}
