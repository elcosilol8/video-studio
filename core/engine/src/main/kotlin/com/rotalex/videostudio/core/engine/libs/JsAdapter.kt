package com.rotalex.videostudio.core.engine.libs

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/**
 * JavaScript engine adapter contract (#96).
 *
 * Chosen library: quickjs-kt (io.github.dokar3:quickjs-kt), Apache-2.0,
 * KMP (Android/JVM/Native), coroutine-integrated, ES modules, bytecode
 * caching, interruptible evaluations. Zipline (Cash App, Apache-2.0)
 * is the documented alternative: stronger for signed downloadable
 * Kotlin/JS bundles, weaker for arbitrary script evaluation in a
 * render factory (its model is compiled guest modules, not ad-hoc
 * preset scripts). See docs/numero-96.md.
 *
 * The engine never lets a script touch the host except through
 * declared bindings, never reads a wall clock (time is injected), and
 * budgets every evaluation in fuel so a preset script cannot hang a
 * render. The fake below is a real (small) interpreter for the subset
 * preset scripts use in tests; it is not a JS engine replacement and
 * says so in its health detail.
 */

// ---------------------------------------------------------------------------
// Value marshalling across the host/guest boundary
// ---------------------------------------------------------------------------

sealed interface JsValue {
    data object Undefined : JsValue

    data object Null : JsValue

    data class Bool(
        val value: Boolean,
    ) : JsValue

    data class Num(
        val value: Double,
    ) : JsValue

    data class Str(
        val value: String,
    ) : JsValue

    data class Arr(
        val items: List<JsValue>,
    ) : JsValue

    data class Obj(
        val entries: Map<String, JsValue>,
    ) : JsValue

    data class HostRef(
        val bindingName: String,
    ) : JsValue

    /** ECMAScript truthiness. */
    val truthy: Boolean
        get() =
            when (this) {
                Undefined, Null -> false
                is Bool -> value
                is Num -> value != 0.0 && !value.isNaN()
                is Str -> value.isNotEmpty()
                is Arr, is Obj, is HostRef -> true
            }

    /** ECMAScript ToNumber for the types we marshal. */
    fun toNumber(): Double =
        when (this) {
            Undefined -> Double.NaN
            Null -> 0.0
            is Bool -> if (value) 1.0 else 0.0
            is Num -> value
            is Str -> value.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }
            is Arr ->
                when (items.size) {
                    0 -> 0.0
                    1 -> items[0].toNumber()
                    else -> Double.NaN
                }
            is Obj, is HostRef -> Double.NaN
        }

    /** ECMAScript ToString for the types we marshal. */
    fun toJsString(): String =
        when (this) {
            Undefined -> "undefined"
            Null -> "null"
            is Bool -> value.toString()
            is Num -> formatJsNumber(value)
            is Str -> value
            is Arr -> items.joinToString(",") { if (it is Null || it is Undefined) "" else it.toJsString() }
            is Obj -> "[object Object]"
            is HostRef -> "[host $bindingName]"
        }

    fun toJson(): JsonValue =
        when (this) {
            Undefined, Null -> JsonValue.Null
            is Bool -> JsonValue.Bool(value)
            is Num -> if (value.isFinite()) JsonValue.Num.of(value) else JsonValue.Null
            is Str -> JsonValue.Str(value)
            is Arr -> JsonValue.Arr(items.map { it.toJson() })
            is Obj -> JsonValue.Obj(entries.map { (k, v) -> k to v.toJson() })
            is HostRef -> JsonValue.Str("[host $bindingName]")
        }

    companion object {
        fun fromJson(json: JsonValue): JsValue =
            when (json) {
                JsonValue.Null -> Null
                is JsonValue.Bool -> Bool(json.value)
                is JsonValue.Num -> Num(json.double)
                is JsonValue.Str -> Str(json.value)
                is JsonValue.Arr -> Arr(json.items.map { fromJson(it) })
                is JsonValue.Obj -> Obj(json.entries.associate { (k, v) -> k to fromJson(v) })
            }

        fun of(value: Any?): JsValue =
            when (value) {
                null -> Null
                is JsValue -> value
                is Boolean -> Bool(value)
                is Int -> Num(value.toDouble())
                is Long -> Num(value.toDouble())
                is Double -> Num(value)
                is Float -> Num(value.toDouble())
                is String -> Str(value)
                is List<*> -> Arr(value.map { of(it) })
                is Map<*, *> -> Obj(value.entries.associate { it.key.toString() to of(it.value) })
                else -> Str(value.toString())
            }

        fun formatJsNumber(value: Double): String =
            when {
                value.isNaN() -> "NaN"
                value == Double.POSITIVE_INFINITY -> "Infinity"
                value == Double.NEGATIVE_INFINITY -> "-Infinity"
                value == 0.0 -> "0"
                value == floor(value) && abs(value) < 1e21 -> value.toLong().toString()
                else -> value.toString()
            }
    }
}

/** Strict equality (===) and loose equality (==) for marshalled values. */
object JsEquality {
    fun strict(
        a: JsValue,
        b: JsValue,
    ): Boolean =
        when {
            a is JsValue.Num && b is JsValue.Num ->
                if (a.value.isNaN() || b.value.isNaN()) false else a.value == b.value
            a::class != b::class -> false
            else -> a == b
        }

    fun loose(
        a: JsValue,
        b: JsValue,
    ): Boolean {
        if (strict(a, b)) return true
        val aNullish = a is JsValue.Null || a is JsValue.Undefined
        val bNullish = b is JsValue.Null || b is JsValue.Undefined
        if (aNullish || bNullish) return aNullish && bNullish
        if (a is JsValue.Bool) return loose(JsValue.Num(a.toNumber()), b)
        if (b is JsValue.Bool) return loose(a, JsValue.Num(b.toNumber()))
        if (a is JsValue.Num && b is JsValue.Str) return a.value == b.toNumber()
        if (a is JsValue.Str && b is JsValue.Num) return a.toNumber() == b.value
        if (a is JsValue.Arr && (b is JsValue.Str || b is JsValue.Num)) return loose(JsValue.Str(a.toJsString()), b)
        if (b is JsValue.Arr && (a is JsValue.Str || a is JsValue.Num)) return loose(a, JsValue.Str(b.toJsString()))
        return false
    }

    fun typeOf(value: JsValue): String =
        when (value) {
            JsValue.Undefined -> "undefined"
            JsValue.Null -> "object"
            is JsValue.Bool -> "boolean"
            is JsValue.Num -> "number"
            is JsValue.Str -> "string"
            is JsValue.Arr, is JsValue.Obj -> "object"
            is JsValue.HostRef -> "function"
        }
}

// ---------------------------------------------------------------------------
// Sandbox policy, budgets, bindings
// ---------------------------------------------------------------------------

enum class JsCapability {
    MATH,
    STRING,
    JSON,
    CONSOLE_LOG,
    HOST_BINDINGS,
    MODULES,
    DATE_NOW,
    RANDOM,
    TIMERS,
    NETWORK,
    FILE_SYSTEM,
    EVAL,
    FUNCTION_CONSTRUCTOR,
}

data class JsSandboxPolicy(
    val allowed: Set<JsCapability> =
        setOf(
            JsCapability.MATH,
            JsCapability.STRING,
            JsCapability.JSON,
            JsCapability.CONSOLE_LOG,
            JsCapability.HOST_BINDINGS,
            JsCapability.MODULES,
        ),
    val maxSourceBytes: Int = 1_048_576,
    val maxStringLength: Int = 1_048_576,
    val maxArrayLength: Int = 1_000_000,
    val maxObjectKeys: Int = 100_000,
    val maxCallDepth: Int = 256,
) {
    init {
        // Determinism: wall clock and unseeded random are never allowed
        // inside a render; time/seed are injected as bindings instead.
        require(JsCapability.DATE_NOW !in allowed) { "Date.now breaks deterministic rendering" }
        require(JsCapability.RANDOM !in allowed) { "Math.random breaks deterministic rendering; inject a seeded RNG" }
        require(maxSourceBytes > 0 && maxCallDepth > 0)
    }

    fun allows(capability: JsCapability): Boolean = capability in allowed

    companion object {
        val PRESET_SCRIPT = JsSandboxPolicy()
        val TRUSTED_PLUGIN =
            JsSandboxPolicy(
                allowed =
                    setOf(
                        JsCapability.MATH,
                        JsCapability.STRING,
                        JsCapability.JSON,
                        JsCapability.CONSOLE_LOG,
                        JsCapability.HOST_BINDINGS,
                        JsCapability.MODULES,
                    ),
                maxSourceBytes = 4_194_304,
            )
    }
}

data class JsBudget(
    val fuel: Long = 1_000_000,
    val timeoutMs: Long = 5_000,
    val maxMemoryBytes: Long = 64L * 1024 * 1024,
) {
    init {
        require(fuel > 0 && timeoutMs > 0 && maxMemoryBytes > 0)
    }

    companion object {
        val PER_FRAME = JsBudget(fuel = 200_000, timeoutMs = 250, maxMemoryBytes = 16L * 1024 * 1024)
        val SETUP = JsBudget(fuel = 5_000_000, timeoutMs = 5_000, maxMemoryBytes = 64L * 1024 * 1024)
    }
}

/** A host function exposed to scripts. Arguments/return are marshalled values only. */
fun interface JsHostFunction {
    fun call(args: List<JsValue>): JsValue
}

data class JsBinding(
    val name: String,
    val function: JsHostFunction,
    val minArgs: Int = 0,
    val maxArgs: Int = Int.MAX_VALUE,
    val description: String = "",
) {
    init {
        require(name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"))) {
            "invalid binding name: $name"
        }
        require(minArgs in 0..maxArgs)
    }

    fun invoke(args: List<JsValue>): JsValue {
        if (args.size < minArgs || args.size > maxArgs) {
            libFail(LibError.InvalidInput("binding $name expects $minArgs..$maxArgs args, got ${args.size}"))
        }
        return function.call(args)
    }
}

class JsBindingRegistry {
    private val bindings = linkedMapOf<String, JsBinding>()

    fun register(binding: JsBinding): JsBindingRegistry =
        apply {
            require(binding.name !in bindings) { "duplicate binding ${binding.name}" }
            bindings[binding.name] = binding
        }

    fun register(
        name: String,
        description: String = "",
        f: (List<JsValue>) -> JsValue,
    ): JsBindingRegistry = register(JsBinding(name, JsHostFunction(f), description = description))

    fun get(name: String): JsBinding? = bindings[name]

    fun names(): List<String> = bindings.keys.toList()

    fun all(): List<JsBinding> = bindings.values.toList()

    val size: Int get() = bindings.size
}

/**
 * Standard deterministic bindings every preset script gets: seeded RNG,
 * injected time, easing helpers. No Date, no Math.random.
 */
object JsStandardBindings {
    fun registry(
        seed: Long,
        timeSeconds: Double,
        frame: Long,
    ): JsBindingRegistry {
        val rng = Deterministic.Rng(seed)
        return JsBindingRegistry()
            .register("host.time", "injected timeline time in seconds") { JsValue.Num(timeSeconds) }
            .register("host.frame", "injected frame index") { JsValue.Num(frame.toDouble()) }
            .register("host.random", "seeded RNG in [0,1)") { JsValue.Num(rng.nextDouble()) }
            .register("host.randomInt", "seeded RNG integer in [0,bound)") { args ->
                val bound = args.firstOrNull()?.toNumber()?.toInt() ?: 0
                if (bound <= 0) libFail(LibError.InvalidInput("randomInt bound must be positive"))
                JsValue.Num(rng.nextInt(bound).toDouble())
            }.register("host.clamp", "clamp(value,min,max)") { args ->
                val v = args.getOrNull(0)?.toNumber() ?: 0.0
                val lo = args.getOrNull(1)?.toNumber() ?: 0.0
                val hi = args.getOrNull(2)?.toNumber() ?: 1.0
                JsValue.Num(Numeric.clamp(v, lo, hi))
            }.register("host.lerp", "lerp(a,b,t)") { args ->
                JsValue.Num(
                    Numeric.lerp(
                        args.getOrNull(0)?.toNumber() ?: 0.0,
                        args.getOrNull(1)?.toNumber() ?: 0.0,
                        args.getOrNull(2)?.toNumber() ?: 0.0,
                    ),
                )
            }.register("host.easeInOut", "cubic ease-in-out of progress") { args ->
                val t = Numeric.clamp01(args.firstOrNull()?.toNumber() ?: 0.0)
                JsValue.Num(if (t < 0.5) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2)
            }
    }
}

// ---------------------------------------------------------------------------
// Modules
// ---------------------------------------------------------------------------

data class JsModule(
    val name: String,
    val source: String,
    val imports: List<String> = JsModuleGraph.parseImports(source),
) {
    val sourceHash: String get() = Deterministic.sha256Hex(source)
    val sizeBytes: Int get() = source.encodeToByteArray().size
}

object JsModuleGraph {
    private val IMPORT_PATTERN =
        Regex(
            """(?:import\s+(?:[^'"]+\s+from\s+)?|export\s+[^'"]+\s+from\s+|require\s*\(\s*)['"]([^'"]+)['"]""",
        )

    fun parseImports(source: String): List<String> =
        IMPORT_PATTERN
            .findAll(source)
            .map { it.groupValues[1] }
            .distinct()
            .toList()

    /** Normalizes `./a/../b.js`, `b`, `/b.js` to a registry key. */
    fun normalize(
        specifier: String,
        fromModule: String? = null,
    ): String {
        var path = specifier.trim()
        if (path.startsWith("./") || path.startsWith("../")) {
            val base = fromModule?.substringBeforeLast('/', "") ?: ""
            val parts = mutableListOf<String>()
            if (base.isNotEmpty()) parts += base.split('/')
            for (segment in path.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts += segment
                }
            }
            path = parts.joinToString("/")
        }
        path = path.removePrefix("/")
        if (!path.endsWith(".js") && !path.endsWith(".mjs") && !path.contains('.')) path += ".js"
        return path
    }

    data class Resolution(
        val order: List<JsModule>,
        val missing: List<String>,
        val cycles: List<List<String>>,
    ) {
        val ok: Boolean get() = missing.isEmpty() && cycles.isEmpty()
    }

    /** Topological order (dependencies first); cycles and missing modules reported, not thrown. */
    fun resolve(
        entry: String,
        modules: Map<String, JsModule>,
    ): Resolution {
        val order = mutableListOf<JsModule>()
        val missing = mutableListOf<String>()
        val cycles = mutableListOf<List<String>>()
        val state = mutableMapOf<String, Int>() // 1=visiting 2=done
        val stack = mutableListOf<String>()

        fun visit(name: String) {
            when (state[name]) {
                2 -> return
                1 -> {
                    val start = stack.indexOf(name)
                    if (start >= 0) cycles += stack.subList(start, stack.size).toList() + name
                    return
                }
            }
            val module = modules[name]
            if (module == null) {
                if (name !in missing) missing += name
                state[name] = 2
                return
            }
            state[name] = 1
            stack += name
            for (imp in module.imports) visit(normalize(imp, name))
            stack.removeAt(stack.size - 1)
            state[name] = 2
            order += module
        }

        visit(normalize(entry))
        return Resolution(order, missing, cycles)
    }

    /** Bytecode cache key: source + engine version + policy-relevant flags. */
    fun bytecodeCacheKey(
        module: JsModule,
        engineVersion: String,
        asModule: Boolean,
    ): String =
        Deterministic.sha256Hex(
            "quickjs|$engineVersion|${if (asModule) "module" else "script"}|${module.name}|${module.sourceHash}",
        )
}

// ---------------------------------------------------------------------------
// Static source audit (before anything reaches the engine)
// ---------------------------------------------------------------------------

data class JsSourceAudit(
    val sizeBytes: Int,
    val imports: List<String>,
    val violations: List<String>,
    val warnings: List<String>,
) {
    val ok: Boolean get() = violations.isEmpty()
}

object JsSourceAuditor {
    private val FORBIDDEN =
        listOf(
            Regex("""\bDate\s*\.\s*now\s*\(""") to JsCapability.DATE_NOW,
            Regex("""\bnew\s+Date\s*\(""") to JsCapability.DATE_NOW,
            Regex("""\bMath\s*\.\s*random\s*\(""") to JsCapability.RANDOM,
            Regex("""\bsetTimeout\s*\(""") to JsCapability.TIMERS,
            Regex("""\bsetInterval\s*\(""") to JsCapability.TIMERS,
            Regex("""\bfetch\s*\(""") to JsCapability.NETWORK,
            Regex("""\bXMLHttpRequest\b""") to JsCapability.NETWORK,
            Regex("""\beval\s*\(""") to JsCapability.EVAL,
            Regex("""\bFunction\s*\(""") to JsCapability.FUNCTION_CONSTRUCTOR,
            Regex("""\bprocess\s*\.""") to JsCapability.FILE_SYSTEM,
            Regex("""\brequire\s*\(\s*['"](?:fs|node:fs|child_process|net|http)['"]""") to JsCapability.FILE_SYSTEM,
        )

    /**
     * Lexical audit with strings/comments blanked first, so
     * `"Date.now()"` in a string is not a violation. This is a policy
     * gate, not a security boundary; the engine sandbox is.
     */
    fun audit(
        source: String,
        policy: JsSandboxPolicy = JsSandboxPolicy.PRESET_SCRIPT,
    ): JsSourceAudit {
        val violations = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val size = source.encodeToByteArray().size
        if (size > policy.maxSourceBytes) {
            violations += "source $size bytes exceeds limit ${policy.maxSourceBytes}"
        }
        val blanked = blankStringsAndComments(source)
        for ((pattern, capability) in FORBIDDEN) {
            if (!policy.allows(capability) && pattern.containsMatchIn(blanked)) {
                violations += "uses forbidden capability $capability (${pattern.pattern})"
            }
        }
        if (Regex("""\bwhile\s*\(\s*true\s*\)""").containsMatchIn(blanked)) {
            warnings += "while(true) loop: relies on fuel/timeout to terminate"
        }
        if (Regex("""\bdebugger\b""").containsMatchIn(blanked)) warnings += "debugger statement present"
        return JsSourceAudit(size, JsModuleGraph.parseImports(source), violations, warnings)
    }

    fun blankStringsAndComments(source: String): String {
        val chars = source.toCharArray()
        var i = 0

        fun blank(
            from: Int,
            to: Int,
        ) {
            for (k in from until minOf(to, chars.size)) if (chars[k] != '\n') chars[k] = ' '
        }
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> {
                    var j = i
                    while (j < source.length && source[j] != '\n') j++
                    blank(i, j)
                    i = j
                }
                source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2)
                    val j = if (end < 0) source.length else end + 2
                    blank(i, j)
                    i = j
                }
                source[i] == '"' || source[i] == '\'' || source[i] == '`' -> {
                    val quote = source[i]
                    var j = i + 1
                    while (j < source.length) {
                        if (source[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (source[j] == quote) {
                            j++
                            break
                        }
                        if (quote != '`' && source[j] == '\n') break
                        j++
                    }
                    blank(i, j)
                    i = j
                }
                else -> i++
            }
        }
        return String(chars)
    }
}

// ---------------------------------------------------------------------------
// Engine contract
// ---------------------------------------------------------------------------

data class JsEvalRequest(
    val source: String,
    val sourceName: String = "<preset>",
    val asModule: Boolean = false,
    val budget: JsBudget = JsBudget.PER_FRAME,
    val policy: JsSandboxPolicy = JsSandboxPolicy.PRESET_SCRIPT,
    val globals: Map<String, JsValue> = emptyMap(),
)

data class JsEvalResult(
    val value: JsValue,
    val consoleLines: List<String> = emptyList(),
    val fuelUsed: Long = 0,
)

interface JsEngine : LibraryAdapter {
    fun evaluate(request: JsEvalRequest): LibResult<JsEvalResult>

    fun compile(module: JsModule): LibResult<ByteArray>

    fun evaluateBytecode(
        bytecode: ByteArray,
        budget: JsBudget = JsBudget.PER_FRAME,
    ): LibResult<JsEvalResult>
}

// ---------------------------------------------------------------------------
// Fake interpreter: real lexer/parser/evaluator for the preset subset
// ---------------------------------------------------------------------------

/**
 * Supported: numbers/strings/booleans/null/undefined, arrays, objects,
 * let/const/var, assignment, if/else, while, for, return, function
 * declarations + arrow functions + closures, ternary, arithmetic /
 * comparison / logical operators, member/index access, Math.*,
 * JSON.parse/stringify, String/Number/Boolean conversions, console.log,
 * host bindings. Not supported (declared, throws Unsupported): classes,
 * async/await, generators, prototypes, regex literals, destructuring,
 * spread, template literal interpolation beyond simple ${expr}.
 */
class FakeJsEngine(
    private val bindings: JsBindingRegistry = JsBindingRegistry(),
) : JsEngine {
    override val adapterId: String = "js-fake"
    private var closed = false
    var evaluationCount: Int = 0
        private set

    override fun health(): AdapterHealth =
        AdapterHealth(
            adapterId,
            if (closed) AdapterState.CLOSED else AdapterState.DEGRADED,
            libraryCoordinate = null,
            detail = "deterministic fake interpreter (preset subset); real adapter is quickjs-kt",
            capabilities = setOf("evaluate", "host-bindings", "fuel-budget"),
        )

    override fun close() {
        closed = true
    }

    override fun evaluate(request: JsEvalRequest): LibResult<JsEvalResult> {
        if (closed) return LibResult.Err(LibError.NotAvailable("engine closed"))
        val audit = JsSourceAuditor.audit(request.source, request.policy)
        if (!audit.ok) {
            return LibResult.Err(LibError.SandboxViolation(audit.violations.joinToString("; ")))
        }
        evaluationCount++
        return LibResult.catching {
            val interpreter = JsInterpreter(bindings, request.budget, request.policy)
            interpreter.run(request.source, request.globals)
        }
    }

    override fun compile(module: JsModule): LibResult<ByteArray> {
        if (closed) return LibResult.Err(LibError.NotAvailable("engine closed"))
        // Fake bytecode = magic + hash + source. The real adapter returns
        // QuickJS bytecode; the cache-key contract is what callers rely on.
        val writer = ByteWriter()
        writer.ascii("VSQJS1")
        writer.bytes(Deterministic.sha256(module.source.encodeToByteArray()))
        writer.u32le(
            module.source
                .encodeToByteArray()
                .size
                .toLong(),
        )
        writer.bytes(module.source.encodeToByteArray())
        return LibResult.Ok(writer.toByteArray())
    }

    override fun evaluateBytecode(
        bytecode: ByteArray,
        budget: JsBudget,
    ): LibResult<JsEvalResult> {
        if (closed) return LibResult.Err(LibError.NotAvailable("engine closed"))
        return LibResult.catching {
            val reader = ByteReader(bytecode)
            val magic = reader.ascii(6)
            if (magic != "VSQJS1") libFail(LibError.InvalidInput("not fake QuickJS bytecode"))
            val hash = reader.bytes(32)
            val length = reader.u32le().toInt()
            val source = reader.bytes(length).decodeToString()
            if (!Deterministic.constantTimeEquals(hash, Deterministic.sha256(source.encodeToByteArray()))) {
                libFail(LibError.InvalidInput("bytecode hash mismatch"))
            }
            val interpreter = JsInterpreter(bindings, budget, JsSandboxPolicy.PRESET_SCRIPT)
            interpreter.run(source, emptyMap())
        }
    }
}

// --- Lexer -----------------------------------------------------------------

internal enum class JsTokenKind { NUMBER, STRING, IDENT, PUNCT, EOF }

internal data class JsToken(
    val kind: JsTokenKind,
    val text: String,
    val position: Int,
)

internal class JsLexer(
    private val source: String,
) {
    private var pos = 0
    private val tokens = mutableListOf<JsToken>()

    fun tokenize(): List<JsToken> {
        while (true) {
            skipWhitespaceAndComments()
            if (pos >= source.length) break
            val start = pos
            val c = source[pos]
            when {
                c.isDigit() || (c == '.' && pos + 1 < source.length && source[pos + 1].isDigit()) ->
                    tokens += JsToken(JsTokenKind.NUMBER, readNumber(), start)
                c == '"' || c == '\'' || c == '`' ->
                    tokens += JsToken(JsTokenKind.STRING, readString(c), start)
                c.isLetter() || c == '_' || c == '$' ->
                    tokens += JsToken(JsTokenKind.IDENT, readIdent(), start)
                else -> tokens += JsToken(JsTokenKind.PUNCT, readPunct(), start)
            }
        }
        tokens += JsToken(JsTokenKind.EOF, "", pos)
        return tokens
    }

    private fun skipWhitespaceAndComments() {
        while (pos < source.length) {
            when {
                source[pos].isWhitespace() -> pos++
                source.startsWith("//", pos) -> {
                    while (pos < source.length && source[pos] != '\n') pos++
                }
                source.startsWith("/*", pos) -> {
                    val end = source.indexOf("*/", pos + 2)
                    pos = if (end < 0) source.length else end + 2
                }
                else -> return
            }
        }
    }

    private fun readNumber(): String {
        val start = pos
        if (source.startsWith("0x", pos) || source.startsWith("0X", pos)) {
            pos += 2
            while (pos < source.length && (source[pos].isDigit() || source[pos] in 'a'..'f' || source[pos] in 'A'..'F')) pos++
            return source.substring(start, pos)
        }
        while (pos < source.length && (source[pos].isDigit() || source[pos] == '.')) {
            // Stop at second dot (member access on literal is not in subset).
            if (source[pos] == '.' && source.substring(start, pos).contains('.')) break
            pos++
        }
        if (pos < source.length && (source[pos] == 'e' || source[pos] == 'E')) {
            var j = pos + 1
            if (j < source.length && (source[j] == '+' || source[j] == '-')) j++
            if (j < source.length && source[j].isDigit()) {
                pos = j
                while (pos < source.length && source[pos].isDigit()) pos++
            }
        }
        return source.substring(start, pos)
    }

    private fun readString(quote: Char): String {
        pos++
        val sb = StringBuilder()
        while (pos < source.length) {
            val c = source[pos++]
            when {
                c == quote -> return sb.toString()
                c == '\\' && pos < source.length -> {
                    when (val e = source[pos++]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('')
                        '0' -> sb.append('\u0000')
                        'u' -> {
                            if (pos + 4 <= source.length) {
                                val hex = source.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                if (code != null) {
                                    sb.append(code.toChar())
                                    pos += 4
                                } else {
                                    sb.append('u')
                                }
                            } else {
                                sb.append('u')
                            }
                        }
                        else -> sb.append(e)
                    }
                }
                quote == '`' && c == '$' && pos < source.length && source[pos] == '{' -> {
                    // Keep interpolation verbatim; evaluator expands simple ${ident}.
                    sb.append("\${")
                    pos++
                    var depth = 1
                    while (pos < source.length && depth > 0) {
                        val ch = source[pos++]
                        if (ch == '{') depth++
                        if (ch == '}') depth--
                        sb.append(ch)
                    }
                }
                else -> sb.append(c)
            }
        }
        libFail(LibError.ParseFailure("unterminated string", pos))
    }

    private fun readIdent(): String {
        val start = pos
        while (pos < source.length && (source[pos].isLetterOrDigit() || source[pos] == '_' || source[pos] == '$')) pos++
        return source.substring(start, pos)
    }

    private fun readPunct(): String {
        val three = source.substring(pos, minOf(pos + 3, source.length))
        val two = source.substring(pos, minOf(pos + 2, source.length))
        for (candidate in listOf("===", "!==", "**=", "...", ">>>", "<<=", ">>=")) {
            if (three == candidate) {
                pos += 3
                return candidate
            }
        }
        for (candidate in listOf(
            "==",
            "!=",
            "<=",
            ">=",
            "&&",
            "||",
            "++",
            "--",
            "+=",
            "-=",
            "*=",
            "/=",
            "%=",
            "=>",
            "**",
            "<<",
            ">>",
            "??",
            "?.",
        )) {
            if (two == candidate) {
                pos += 2
                return candidate
            }
        }
        val c = source[pos++]
        if (c !in "(){}[];,.:?+-*/%<>=!&|^~") {
            libFail(LibError.ParseFailure("unexpected character '$c'", pos - 1))
        }
        return c.toString()
    }
}

// --- AST + parser ------------------------------------------------------------

internal sealed interface JsExpr {
    data class Literal(
        val value: JsValue,
    ) : JsExpr

    data class Template(
        val raw: String,
    ) : JsExpr

    data class Ident(
        val name: String,
    ) : JsExpr

    data class ArrayLit(
        val items: List<JsExpr>,
    ) : JsExpr

    data class ObjectLit(
        val entries: List<Pair<String, JsExpr>>,
    ) : JsExpr

    data class Unary(
        val op: String,
        val expr: JsExpr,
    ) : JsExpr

    data class Binary(
        val op: String,
        val left: JsExpr,
        val right: JsExpr,
    ) : JsExpr

    data class Ternary(
        val cond: JsExpr,
        val then: JsExpr,
        val otherwise: JsExpr,
    ) : JsExpr

    data class Assign(
        val target: JsExpr,
        val op: String,
        val value: JsExpr,
    ) : JsExpr

    data class Call(
        val callee: JsExpr,
        val args: List<JsExpr>,
    ) : JsExpr

    data class Member(
        val obj: JsExpr,
        val name: String,
    ) : JsExpr

    data class Index(
        val obj: JsExpr,
        val index: JsExpr,
    ) : JsExpr

    data class FunctionLit(
        val name: String?,
        val params: List<String>,
        val body: List<JsStmt>,
    ) : JsExpr

    data class Postfix(
        val op: String,
        val expr: JsExpr,
    ) : JsExpr
}

internal sealed interface JsStmt {
    data class ExprStmt(
        val expr: JsExpr,
    ) : JsStmt

    data class Decl(
        val kind: String,
        val declarations: List<Pair<String, JsExpr?>>,
    ) : JsStmt

    data class If(
        val cond: JsExpr,
        val then: List<JsStmt>,
        val otherwise: List<JsStmt>,
    ) : JsStmt

    data class While(
        val cond: JsExpr,
        val body: List<JsStmt>,
    ) : JsStmt

    data class For(
        val init: JsStmt?,
        val cond: JsExpr?,
        val update: JsExpr?,
        val body: List<JsStmt>,
    ) : JsStmt

    data class ForOf(
        val name: String,
        val iterable: JsExpr,
        val body: List<JsStmt>,
    ) : JsStmt

    data class Return(
        val expr: JsExpr?,
    ) : JsStmt

    class Break : JsStmt

    class Continue : JsStmt

    data class FunctionDecl(
        val name: String,
        val params: List<String>,
        val body: List<JsStmt>,
    ) : JsStmt

    data class Block(
        val statements: List<JsStmt>,
    ) : JsStmt
}

internal class JsParser(
    private val tokens: List<JsToken>,
) {
    private var pos = 0

    private fun peek(): JsToken = tokens[pos]

    private fun next(): JsToken = tokens[pos++]

    private fun atPunct(p: String): Boolean = peek().kind == JsTokenKind.PUNCT && peek().text == p

    private fun atIdent(name: String): Boolean = peek().kind == JsTokenKind.IDENT && peek().text == name

    private fun expectPunct(p: String) {
        if (!atPunct(p)) fail("expected '$p', got '${peek().text}'")
        pos++
    }

    private fun fail(message: String): Nothing = libFail(LibError.ParseFailure("$message at ${peek().position}", peek().position))

    private fun consumeSemicolon() {
        if (atPunct(";")) pos++
    }

    fun parseProgram(): List<JsStmt> {
        val statements = mutableListOf<JsStmt>()
        while (peek().kind != JsTokenKind.EOF) statements += parseStatement()
        return statements
    }

    private fun parseBlock(): List<JsStmt> {
        expectPunct("{")
        val statements = mutableListOf<JsStmt>()
        while (!atPunct("}")) {
            if (peek().kind == JsTokenKind.EOF) fail("unterminated block")
            statements += parseStatement()
        }
        expectPunct("}")
        return statements
    }

    private fun parseStatementOrBlock(): List<JsStmt> = if (atPunct("{")) parseBlock() else listOf(parseStatement())

    private fun parseStatement(): JsStmt {
        when {
            atPunct(";") -> {
                pos++
                return JsStmt.Block(emptyList())
            }
            atPunct("{") -> return JsStmt.Block(parseBlock())
            atIdent("let") || atIdent("const") || atIdent("var") -> {
                val kind = next().text
                val declarations = parseDeclarations()
                consumeSemicolon()
                return JsStmt.Decl(kind, declarations)
            }
            atIdent("if") -> {
                next()
                expectPunct("(")
                val cond = parseExpression()
                expectPunct(")")
                val then = parseStatementOrBlock()
                val otherwise =
                    if (atIdent("else")) {
                        next()
                        parseStatementOrBlock()
                    } else {
                        emptyList()
                    }
                return JsStmt.If(cond, then, otherwise)
            }
            atIdent("while") -> {
                next()
                expectPunct("(")
                val cond = parseExpression()
                expectPunct(")")
                return JsStmt.While(cond, parseStatementOrBlock())
            }
            atIdent("for") -> return parseFor()
            atIdent("return") -> {
                next()
                val expr = if (atPunct(";") || atPunct("}") || peek().kind == JsTokenKind.EOF) null else parseExpression()
                consumeSemicolon()
                return JsStmt.Return(expr)
            }
            atIdent("break") -> {
                next()
                consumeSemicolon()
                return JsStmt.Break()
            }
            atIdent("continue") -> {
                next()
                consumeSemicolon()
                return JsStmt.Continue()
            }
            atIdent("function") -> {
                next()
                val name = if (peek().kind == JsTokenKind.IDENT) next().text else fail("function name required")
                val (params, body) = parseFunctionTail()
                return JsStmt.FunctionDecl(name, params, body)
            }
            atIdent("class") || atIdent("async") || atIdent("await") || atIdent("yield") ->
                libFail(LibError.Unsupported("fake interpreter does not support '${peek().text}'", peek().text))
            atIdent("export") -> {
                next()
                if (atIdent("default")) next()
                return parseStatement()
            }
            atIdent("import") -> {
                // Imports are resolved by JsModuleGraph before evaluation;
                // the fake treats the statement as a no-op declaration.
                while (!atPunct(";") && peek().kind != JsTokenKind.EOF) pos++
                consumeSemicolon()
                return JsStmt.Block(emptyList())
            }
            else -> {
                val expr = parseExpression()
                consumeSemicolon()
                return JsStmt.ExprStmt(expr)
            }
        }
    }

    private fun parseDeclarations(): List<Pair<String, JsExpr?>> {
        val declarations = mutableListOf<Pair<String, JsExpr?>>()
        while (true) {
            if (peek().kind != JsTokenKind.IDENT) fail("expected identifier in declaration")
            val name = next().text
            val init =
                if (atPunct("=")) {
                    next()
                    parseAssignment()
                } else {
                    null
                }
            declarations += name to init
            if (atPunct(",")) {
                next()
                continue
            }
            return declarations
        }
    }

    private fun parseFor(): JsStmt {
        next() // for
        expectPunct("(")
        var init: JsStmt? = null
        var forOfName: String? = null
        if (!atPunct(";")) {
            if (atIdent("let") || atIdent("const") || atIdent("var")) {
                val kind = next().text
                if (peek().kind != JsTokenKind.IDENT) fail("expected identifier in for declaration")
                val name = next().text
                if (atIdent("of")) {
                    next()
                    val iterable = parseExpression()
                    expectPunct(")")
                    return JsStmt.ForOf(name, iterable, parseStatementOrBlock())
                }
                val firstInit =
                    if (atPunct("=")) {
                        next()
                        parseAssignment()
                    } else {
                        null
                    }
                val declarations = mutableListOf(name to firstInit)
                while (atPunct(",")) {
                    next()
                    if (peek().kind != JsTokenKind.IDENT) fail("expected identifier")
                    val n = next().text
                    val v =
                        if (atPunct("=")) {
                            next()
                            parseAssignment()
                        } else {
                            null
                        }
                    declarations += n to v
                }
                init = JsStmt.Decl(kind, declarations)
            } else {
                val expr = parseExpression()
                if (atIdent("of") && expr is JsExpr.Ident) {
                    forOfName = expr.name
                    next()
                    val iterable = parseExpression()
                    expectPunct(")")
                    return JsStmt.ForOf(forOfName, iterable, parseStatementOrBlock())
                }
                init = JsStmt.ExprStmt(expr)
            }
        }
        expectPunct(";")
        val cond = if (atPunct(";")) null else parseExpression()
        expectPunct(";")
        val update = if (atPunct(")")) null else parseExpression()
        expectPunct(")")
        return JsStmt.For(init, cond, update, parseStatementOrBlock())
    }

    private fun parseFunctionTail(): Pair<List<String>, List<JsStmt>> {
        expectPunct("(")
        val params = mutableListOf<String>()
        if (!atPunct(")")) {
            while (true) {
                if (peek().kind != JsTokenKind.IDENT) fail("expected parameter name")
                params += next().text
                if (atPunct("=")) {
                    next()
                    parseAssignment()
                } // default values parsed, not applied
                if (atPunct(",")) {
                    next()
                    continue
                }
                break
            }
        }
        expectPunct(")")
        return params to parseBlock()
    }

    fun parseExpression(): JsExpr = parseAssignment()

    private fun parseAssignment(): JsExpr {
        // Arrow function: ident => body | (params) => body
        if (peek().kind == JsTokenKind.IDENT && tokens.getOrNull(pos + 1)?.text == "=>") {
            val param = next().text
            next() // =>
            return JsExpr.FunctionLit(null, listOf(param), parseArrowBody())
        }
        if (atPunct("(")) {
            val saved = pos
            val params = tryParseArrowParams()
            if (params != null) return JsExpr.FunctionLit(null, params, parseArrowBody())
            pos = saved
        }
        val left = parseTernary()
        val op = peek().text
        if (peek().kind == JsTokenKind.PUNCT && op in setOf("=", "+=", "-=", "*=", "/=", "%=")) {
            next()
            return JsExpr.Assign(left, op, parseAssignment())
        }
        return left
    }

    private fun tryParseArrowParams(): List<String>? {
        var look = pos + 1
        val params = mutableListOf<String>()
        if (tokens.getOrNull(look)?.text == ")") {
            look++
        } else {
            while (true) {
                val token = tokens.getOrNull(look) ?: return null
                if (token.kind != JsTokenKind.IDENT) return null
                params += token.text
                look++
                when (tokens.getOrNull(look)?.text) {
                    "," -> look++
                    ")" -> {
                        look++
                        break
                    }
                    else -> return null
                }
            }
        }
        if (tokens.getOrNull(look)?.text != "=>") return null
        pos = look + 1
        return params
    }

    private fun parseArrowBody(): List<JsStmt> = if (atPunct("{")) parseBlock() else listOf(JsStmt.Return(parseAssignment()))

    private fun parseTernary(): JsExpr {
        val cond = parseBinary(0)
        if (atPunct("?")) {
            next()
            val then = parseAssignment()
            expectPunct(":")
            val otherwise = parseAssignment()
            return JsExpr.Ternary(cond, then, otherwise)
        }
        return cond
    }

    private val precedence =
        listOf(
            setOf("??"),
            setOf("||"),
            setOf("&&"),
            setOf("|"),
            setOf("^"),
            setOf("&"),
            setOf("==", "!=", "===", "!=="),
            setOf("<", "<=", ">", ">="),
            setOf("<<", ">>", ">>>"),
            setOf("+", "-"),
            setOf("*", "/", "%"),
            setOf("**"),
        )

    private fun parseBinary(level: Int): JsExpr {
        if (level >= precedence.size) return parseUnary()
        var left = parseBinary(level + 1)
        while (peek().kind == JsTokenKind.PUNCT && peek().text in precedence[level]) {
            val op = next().text
            val right = parseBinary(level + 1)
            left = JsExpr.Binary(op, left, right)
        }
        // `in` / `instanceof` are outside the subset but common enough to name.
        if (atIdent("in") || atIdent("instanceof")) {
            libFail(LibError.Unsupported("fake interpreter does not support '${peek().text}'", peek().text))
        }
        return left
    }

    private fun parseUnary(): JsExpr {
        when {
            atPunct("!") || atPunct("-") || atPunct("+") || atPunct("~") -> {
                val op = next().text
                return JsExpr.Unary(op, parseUnary())
            }
            atPunct("++") || atPunct("--") -> {
                val op = next().text
                return JsExpr.Unary("pre$op", parseUnary())
            }
            atIdent("typeof") -> {
                next()
                return JsExpr.Unary("typeof", parseUnary())
            }
            atIdent("void") -> {
                next()
                return JsExpr.Unary("void", parseUnary())
            }
            atIdent("delete") -> libFail(LibError.Unsupported("fake interpreter does not support delete", "delete"))
            else -> return parsePostfix()
        }
    }

    private fun parsePostfix(): JsExpr {
        var expr = parsePrimary()
        while (true) {
            expr =
                when {
                    atPunct(".") -> {
                        next()
                        if (peek().kind != JsTokenKind.IDENT) fail("expected property name after '.'")
                        JsExpr.Member(expr, next().text)
                    }
                    atPunct("?.") -> {
                        next()
                        if (peek().kind != JsTokenKind.IDENT) fail("expected property name after '?.'")
                        JsExpr.Member(expr, next().text)
                    }
                    atPunct("[") -> {
                        next()
                        val index = parseExpression()
                        expectPunct("]")
                        JsExpr.Index(expr, index)
                    }
                    atPunct("(") -> {
                        next()
                        val args = mutableListOf<JsExpr>()
                        if (!atPunct(")")) {
                            while (true) {
                                args += parseAssignment()
                                if (atPunct(",")) {
                                    next()
                                    continue
                                }
                                break
                            }
                        }
                        expectPunct(")")
                        JsExpr.Call(expr, args)
                    }
                    atPunct("++") || atPunct("--") -> JsExpr.Postfix(next().text, expr)
                    else -> return expr
                }
        }
    }

    private fun parsePrimary(): JsExpr {
        val token = peek()
        return when (token.kind) {
            JsTokenKind.NUMBER -> {
                next()
                val value =
                    if (token.text.startsWith("0x") || token.text.startsWith("0X")) {
                        token.text
                            .drop(2)
                            .toLongOrNull(16)
                            ?.toDouble() ?: fail("bad hex literal")
                    } else {
                        token.text.toDoubleOrNull() ?: fail("bad number literal")
                    }
                JsExpr.Literal(JsValue.Num(value))
            }
            JsTokenKind.STRING -> {
                next()
                if (token.text.contains("\${")) {
                    JsExpr.Template(token.text)
                } else {
                    JsExpr.Literal(JsValue.Str(token.text))
                }
            }
            JsTokenKind.IDENT ->
                when (token.text) {
                    "true" -> {
                        next()
                        JsExpr.Literal(JsValue.Bool(true))
                    }
                    "false" -> {
                        next()
                        JsExpr.Literal(JsValue.Bool(false))
                    }
                    "null" -> {
                        next()
                        JsExpr.Literal(JsValue.Null)
                    }
                    "undefined" -> {
                        next()
                        JsExpr.Literal(JsValue.Undefined)
                    }
                    "NaN" -> {
                        next()
                        JsExpr.Literal(JsValue.Num(Double.NaN))
                    }
                    "Infinity" -> {
                        next()
                        JsExpr.Literal(JsValue.Num(Double.POSITIVE_INFINITY))
                    }
                    "function" -> {
                        next()
                        val name = if (peek().kind == JsTokenKind.IDENT) next().text else null
                        val (params, body) = parseFunctionTail()
                        JsExpr.FunctionLit(name, params, body)
                    }
                    "new" -> libFail(LibError.Unsupported("fake interpreter does not support new", "new"))
                    else -> {
                        next()
                        JsExpr.Ident(token.text)
                    }
                }
            JsTokenKind.PUNCT ->
                when (token.text) {
                    "(" -> {
                        next()
                        val inner = parseExpression()
                        expectPunct(")")
                        inner
                    }
                    "[" -> {
                        next()
                        val items = mutableListOf<JsExpr>()
                        if (!atPunct("]")) {
                            while (true) {
                                items += parseAssignment()
                                if (atPunct(",")) {
                                    next()
                                    if (atPunct("]")) break
                                    continue
                                }
                                break
                            }
                        }
                        expectPunct("]")
                        JsExpr.ArrayLit(items)
                    }
                    "{" -> {
                        next()
                        val entries = mutableListOf<Pair<String, JsExpr>>()
                        if (!atPunct("}")) {
                            while (true) {
                                val key =
                                    when (peek().kind) {
                                        JsTokenKind.IDENT, JsTokenKind.STRING -> next().text
                                        JsTokenKind.NUMBER -> next().text
                                        else -> fail("expected object key")
                                    }
                                val value =
                                    if (atPunct(":")) {
                                        next()
                                        parseAssignment()
                                    } else {
                                        JsExpr.Ident(key)
                                    }
                                entries += key to value
                                if (atPunct(",")) {
                                    next()
                                    if (atPunct("}")) break
                                    continue
                                }
                                break
                            }
                        }
                        expectPunct("}")
                        JsExpr.ObjectLit(entries)
                    }
                    else -> fail("unexpected '${token.text}'")
                }
            JsTokenKind.EOF -> fail("unexpected end of input")
        }
    }
}

// --- Interpreter -------------------------------------------------------------

internal sealed interface JsCallable {
    data class Closure(
        val name: String?,
        val params: List<String>,
        val body: List<JsStmt>,
        val env: JsEnv,
    ) : JsCallable

    data class Host(
        val binding: JsBinding,
    ) : JsCallable

    data class Builtin(
        val name: String,
        val f: (List<JsValue>) -> JsValue,
    ) : JsCallable
}

internal class JsEnv(
    private val parent: JsEnv? = null,
) {
    private val vars = mutableMapOf<String, JsValue>()
    private val consts = mutableSetOf<String>()
    val callables = mutableMapOf<String, JsCallable>()

    fun define(
        name: String,
        value: JsValue,
        constant: Boolean = false,
    ) {
        vars[name] = value
        if (constant) consts += name else consts -= name
    }

    fun defineCallable(
        name: String,
        callable: JsCallable,
    ) {
        callables[name] = callable
        vars[name] = JsValue.HostRef(name)
    }

    fun lookup(name: String): JsValue? = vars[name] ?: parent?.lookup(name)

    fun lookupCallable(name: String): JsCallable? = callables[name] ?: parent?.lookupCallable(name)

    fun assign(
        name: String,
        value: JsValue,
    ): Boolean {
        if (vars.containsKey(name)) {
            if (name in consts) {
                libFail(LibError.Trap("assignment to constant '$name'", "TypeError"))
            }
            vars[name] = value
            return true
        }
        return parent?.assign(name, value) ?: false
    }

    /**
     * Writes back a mutated container (member/index assignment). The
     * binding itself is not reassigned, so `const o = {}; o.x = 1` is
     * legal JS even though `o = {}` traps.
     */
    fun mutate(
        name: String,
        value: JsValue,
    ): Boolean {
        if (vars.containsKey(name)) {
            vars[name] = value
            return true
        }
        return parent?.mutate(name, value) ?: false
    }

    fun child(): JsEnv = JsEnv(this)
}

internal class JsInterpreter(
    private val bindings: JsBindingRegistry,
    private val budget: JsBudget,
    private val policy: JsSandboxPolicy,
) {
    private var fuelLeft: Long = budget.fuel
    private var callDepth: Int = 0

    // Function values are HostRefs; the callable behind a ref must
    // outlive the env that created it (a closure returned from a call
    // is invoked from a scope where its temp name was never defined).
    private val callablesByRef = mutableMapOf<String, JsCallable>()
    private var nextFunctionRef: Int = 0

    private fun resolveCallable(
        ref: String,
        env: JsEnv,
    ): JsCallable? = callablesByRef[ref] ?: env.lookupCallable(ref)

    private val consoleLines = mutableListOf<String>()

    private class ReturnSignal(
        val value: JsValue,
    ) : RuntimeException()

    private class BreakSignal : RuntimeException()

    private class ContinueSignal : RuntimeException()

    fun run(
        source: String,
        globals: Map<String, JsValue>,
    ): JsEvalResult {
        val tokens = JsLexer(source).tokenize()
        val program = JsParser(tokens).parseProgram()
        val env = JsEnv()
        installBuiltins(env)
        for ((name, value) in globals) env.define(name, value)
        for (binding in bindings.all()) env.defineCallable(binding.name, JsCallable.Host(binding))
        var last: JsValue = JsValue.Undefined
        try {
            for (stmt in program) {
                val value = exec(stmt, env)
                // Script completion value: last non-empty statement value
                // (an if/block/loop ending in an expression counts).
                if (value !is JsValue.Undefined) last = value
            }
        } catch (signal: ReturnSignal) {
            last = signal.value
        }
        return JsEvalResult(last, consoleLines.toList(), budget.fuel - fuelLeft)
    }

    private fun burn(amount: Long = 1) {
        fuelLeft -= amount
        if (fuelLeft < 0) {
            libFail(LibError.Timeout(budget.timeoutMs, "fuel budget ${budget.fuel} exhausted"))
        }
    }

    private fun installBuiltins(env: JsEnv) {
        fun builtin(
            name: String,
            f: (List<JsValue>) -> JsValue,
        ) = env.defineCallable(name, JsCallable.Builtin(name, f))

        // Math.* resolved through member access on a marker object.
        env.define("Math", JsValue.Obj(emptyMap()))
        env.define("JSON", JsValue.Obj(emptyMap()))
        env.define("console", JsValue.Obj(emptyMap()))
        builtin("console.log") { args ->
            consoleLines += args.joinToString(" ") { it.toJsString() }
            JsValue.Undefined
        }
        builtin("JSON.stringify") { args ->
            val value = args.firstOrNull() ?: JsValue.Undefined
            if (value is JsValue.Undefined) JsValue.Undefined else JsValue.Str(value.toJson().render())
        }
        builtin("JSON.parse") { args ->
            val text = args.firstOrNull()?.toJsString() ?: ""
            when (val parsed = JsonParser.parse(text)) {
                is LibResult.Ok -> JsValue.fromJson(parsed.value)
                is LibResult.Err -> libFail(LibError.Trap("JSON.parse: ${parsed.error.message}", "SyntaxError"))
            }
        }
        builtin("String") { args -> JsValue.Str(args.firstOrNull()?.toJsString() ?: "") }
        builtin("Number") { args -> JsValue.Num(args.firstOrNull()?.toNumber() ?: 0.0) }
        builtin("Boolean") { args -> JsValue.Bool(args.firstOrNull()?.truthy ?: false) }
        builtin("parseInt") { args ->
            var text = args.firstOrNull()?.toJsString()?.trim() ?: ""
            var radix = args.getOrNull(1)?.toNumber()?.toInt() ?: 0
            var sign = 1.0
            if (text.startsWith("-")) {
                sign = -1.0
                text = text.drop(1)
            } else if (text.startsWith("+")) {
                text = text.drop(1)
            }
            if (radix == 0) {
                radix = if (text.startsWith("0x", ignoreCase = true)) 16 else 10
            }
            if (radix == 16 && text.startsWith("0x", ignoreCase = true)) text = text.drop(2)
            val digits = text.takeWhile { it.digitToIntOrNull(radix) != null }
            val value =
                if (radix in 2..36 && digits.isNotEmpty()) {
                    digits.toLongOrNull(radix)?.toDouble()?.times(sign)
                } else {
                    null
                }
            JsValue.Num(value ?: Double.NaN)
        }
        builtin("parseFloat") { args ->
            val text = args.firstOrNull()?.toJsString()?.trim() ?: ""
            val match = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").find(text)?.value
            JsValue.Num(match?.toDoubleOrNull() ?: Double.NaN)
        }
        builtin("isNaN") { args -> JsValue.Bool((args.firstOrNull()?.toNumber() ?: Double.NaN).isNaN()) }
        builtin("isFinite") { args -> JsValue.Bool((args.firstOrNull()?.toNumber() ?: Double.NaN).isFinite()) }
    }

    private fun mathFunction(name: String): ((List<JsValue>) -> JsValue)? {
        fun unary(f: (Double) -> Double): (List<JsValue>) -> JsValue =
            { args -> JsValue.Num(f(args.firstOrNull()?.toNumber() ?: Double.NaN)) }

        fun binary(f: (Double, Double) -> Double): (List<JsValue>) -> JsValue =
            { args -> JsValue.Num(f(args.getOrNull(0)?.toNumber() ?: Double.NaN, args.getOrNull(1)?.toNumber() ?: Double.NaN)) }
        return when (name) {
            "abs" -> unary { abs(it) }
            "floor" -> unary { floor(it) }
            "ceil" -> unary { kotlin.math.ceil(it) }
            "round" -> unary { round(it) }
            "trunc" -> unary { kotlin.math.truncate(it) }
            "sqrt" -> unary { sqrt(it) }
            "sin" -> unary { kotlin.math.sin(it) }
            "cos" -> unary { kotlin.math.cos(it) }
            "tan" -> unary { kotlin.math.tan(it) }
            "asin" -> unary { kotlin.math.asin(it) }
            "acos" -> unary { kotlin.math.acos(it) }
            "atan" -> unary { kotlin.math.atan(it) }
            "exp" -> unary { kotlin.math.exp(it) }
            "log" -> unary { kotlin.math.ln(it) }
            "log2" -> unary { kotlin.math.log2(it) }
            "log10" -> unary { kotlin.math.log10(it) }
            "sign" -> unary { kotlin.math.sign(it) }
            "pow" -> binary { a, b -> a.pow(b) }
            "atan2" -> binary { a, b -> kotlin.math.atan2(a, b) }
            "min" -> { args -> JsValue.Num(args.minOfOrNull { it.toNumber() } ?: Double.POSITIVE_INFINITY) }
            "max" -> { args -> JsValue.Num(args.maxOfOrNull { it.toNumber() } ?: Double.NEGATIVE_INFINITY) }
            "hypot" -> { args ->
                JsValue.Num(
                    sqrt(
                        args.sumOf {
                            val n = it.toNumber()
                            n * n
                        },
                    ),
                )
            }
            "clamp" -> { args ->
                JsValue.Num(
                    Numeric.clamp(
                        args.getOrNull(0)?.toNumber() ?: 0.0,
                        args.getOrNull(1)?.toNumber() ?: 0.0,
                        args.getOrNull(2)?.toNumber() ?: 1.0,
                    ),
                )
            }
            else -> null
        }
    }

    private fun mathConstant(name: String): Double? =
        when (name) {
            "PI" -> Math.PI
            "E" -> Math.E
            "SQRT2" -> sqrt(2.0)
            "LN2" -> kotlin.math.ln(2.0)
            "LN10" -> kotlin.math.ln(10.0)
            else -> null
        }

    private fun exec(
        stmt: JsStmt,
        env: JsEnv,
    ): JsValue {
        burn()
        return when (stmt) {
            is JsStmt.ExprStmt -> eval(stmt.expr, env)
            is JsStmt.Decl -> {
                for ((name, init) in stmt.declarations) {
                    val value = init?.let { eval(it, env) } ?: JsValue.Undefined
                    if (value is JsValue.HostRef && init is JsExpr.FunctionLit) {
                        // Function literal already registered under a temp name.
                    }
                    env.define(name, value, constant = stmt.kind == "const")
                    if (init is JsExpr.FunctionLit) {
                        env.defineCallable(name, JsCallable.Closure(name, init.params, init.body, env))
                    }
                }
                JsValue.Undefined
            }
            is JsStmt.If -> {
                val branch = if (eval(stmt.cond, env).truthy) stmt.then else stmt.otherwise
                execBlock(branch, env.child())
            }
            is JsStmt.While -> {
                var result: JsValue = JsValue.Undefined
                while (eval(stmt.cond, env).truthy) {
                    burn()
                    try {
                        result = execBlock(stmt.body, env.child())
                    } catch (signal: BreakSignal) {
                        break
                    } catch (signal: ContinueSignal) {
                        continue
                    }
                }
                result
            }
            is JsStmt.For -> {
                val loopEnv = env.child()
                stmt.init?.let { exec(it, loopEnv) }
                var result: JsValue = JsValue.Undefined
                while (stmt.cond == null || eval(stmt.cond, loopEnv).truthy) {
                    burn()
                    try {
                        result = execBlock(stmt.body, loopEnv.child())
                    } catch (signal: BreakSignal) {
                        break
                    } catch (signal: ContinueSignal) {
                        // fall through to update
                    }
                    stmt.update?.let { eval(it, loopEnv) }
                }
                result
            }
            is JsStmt.ForOf -> {
                val iterable = eval(stmt.iterable, env)
                val items =
                    when (iterable) {
                        is JsValue.Arr -> iterable.items
                        is JsValue.Str -> iterable.value.map { JsValue.Str(it.toString()) }
                        else -> libFail(LibError.Trap("value is not iterable", "TypeError"))
                    }
                var result: JsValue = JsValue.Undefined
                for (item in items) {
                    burn()
                    val iterEnv = env.child()
                    iterEnv.define(stmt.name, item)
                    try {
                        result = execBlock(stmt.body, iterEnv)
                    } catch (signal: BreakSignal) {
                        break
                    } catch (signal: ContinueSignal) {
                        continue
                    }
                }
                result
            }
            is JsStmt.Return -> throw ReturnSignal(stmt.expr?.let { eval(it, env) } ?: JsValue.Undefined)
            is JsStmt.Break -> throw BreakSignal()
            is JsStmt.Continue -> throw ContinueSignal()
            is JsStmt.FunctionDecl -> {
                env.defineCallable(stmt.name, JsCallable.Closure(stmt.name, stmt.params, stmt.body, env))
                JsValue.Undefined
            }
            is JsStmt.Block -> execBlock(stmt.statements, env.child())
        }
    }

    private fun execBlock(
        statements: List<JsStmt>,
        env: JsEnv,
    ): JsValue {
        var result: JsValue = JsValue.Undefined
        for (stmt in statements) {
            val value = exec(stmt, env)
            if (stmt is JsStmt.ExprStmt) result = value
        }
        return result
    }

    private fun eval(
        expr: JsExpr,
        env: JsEnv,
    ): JsValue {
        burn()
        return when (expr) {
            is JsExpr.Literal -> expr.value
            is JsExpr.Template -> JsValue.Str(expandTemplate(expr.raw, env))
            is JsExpr.Ident ->
                env.lookup(expr.name)
                    ?: libFail(LibError.Trap("'${expr.name}' is not defined", "ReferenceError"))
            is JsExpr.ArrayLit -> {
                if (expr.items.size > policy.maxArrayLength) {
                    libFail(LibError.ResourceLimit("array length", policy.maxArrayLength.toLong(), expr.items.size.toLong()))
                }
                JsValue.Arr(expr.items.map { eval(it, env) })
            }
            is JsExpr.ObjectLit -> {
                if (expr.entries.size > policy.maxObjectKeys) {
                    libFail(LibError.ResourceLimit("object keys", policy.maxObjectKeys.toLong(), expr.entries.size.toLong()))
                }
                JsValue.Obj(expr.entries.associate { (k, v) -> k to eval(v, env) })
            }
            is JsExpr.Unary -> evalUnary(expr, env)
            is JsExpr.Binary -> evalBinary(expr, env)
            is JsExpr.Ternary ->
                if (eval(expr.cond, env).truthy) eval(expr.then, env) else eval(expr.otherwise, env)
            is JsExpr.Assign -> evalAssign(expr, env)
            is JsExpr.Call -> evalCall(expr, env)
            is JsExpr.Member -> memberValue(eval(expr.obj, env), expr.name, expr.obj)
            is JsExpr.Index -> {
                val target = eval(expr.obj, env)
                val index = eval(expr.index, env)
                indexValue(target, index)
            }
            is JsExpr.FunctionLit -> {
                val ref = "<fn-${nextFunctionRef++}>"
                val closure = JsCallable.Closure(expr.name, expr.params, expr.body, env)
                callablesByRef[ref] = closure
                if (expr.name != null) env.defineCallable(expr.name, closure)
                JsValue.HostRef(ref)
            }
            is JsExpr.Postfix -> {
                val current = eval(expr.expr, env).toNumber()
                val updated = if (expr.op == "++") current + 1 else current - 1
                assignTo(expr.expr, JsValue.Num(updated), env)
                JsValue.Num(current)
            }
        }
    }

    private fun expandTemplate(
        raw: String,
        env: JsEnv,
    ): String {
        val pattern = Regex("""\$\{([^}]*)\}""")
        return pattern.replace(raw) { match ->
            val inner = match.groupValues[1].trim()
            val value =
                if (inner.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*"))) {
                    env.lookup(inner) ?: JsValue.Undefined
                } else {
                    val tokens = JsLexer(inner).tokenize()
                    val parser = JsParser(tokens)
                    eval(parser.parseExpression(), env)
                }
            value.toJsString()
        }
    }

    private fun evalUnary(
        expr: JsExpr.Unary,
        env: JsEnv,
    ): JsValue =
        when (expr.op) {
            "!" -> JsValue.Bool(!eval(expr.expr, env).truthy)
            "-" -> JsValue.Num(-eval(expr.expr, env).toNumber())
            "+" -> JsValue.Num(eval(expr.expr, env).toNumber())
            "~" ->
                JsValue.Num(
                    eval(expr.expr, env)
                        .toNumber()
                        .toInt()
                        .inv()
                        .toDouble(),
                )
            "typeof" -> {
                val value =
                    try {
                        eval(expr.expr, env)
                    } catch (e: LibException) {
                        if (e.error is LibError.Trap && (e.error as LibError.Trap).kind == "ReferenceError") {
                            return JsValue.Str("undefined")
                        }
                        throw e
                    }
                JsValue.Str(JsEquality.typeOf(value))
            }
            "void" -> {
                eval(expr.expr, env)
                JsValue.Undefined
            }
            "pre++", "pre--" -> {
                val current = eval(expr.expr, env).toNumber()
                val updated = if (expr.op == "pre++") current + 1 else current - 1
                assignTo(expr.expr, JsValue.Num(updated), env)
                JsValue.Num(updated)
            }
            else -> libFail(LibError.Unsupported("unary operator ${expr.op}", expr.op))
        }

    private fun evalBinary(
        expr: JsExpr.Binary,
        env: JsEnv,
    ): JsValue {
        when (expr.op) {
            "&&" -> {
                val left = eval(expr.left, env)
                return if (!left.truthy) left else eval(expr.right, env)
            }
            "||" -> {
                val left = eval(expr.left, env)
                return if (left.truthy) left else eval(expr.right, env)
            }
            "??" -> {
                val left = eval(expr.left, env)
                return if (left is JsValue.Null || left is JsValue.Undefined) eval(expr.right, env) else left
            }
        }
        val left = eval(expr.left, env)
        val right = eval(expr.right, env)
        return when (expr.op) {
            "+" ->
                if (left is JsValue.Str || right is JsValue.Str) {
                    val joined = left.toJsString() + right.toJsString()
                    if (joined.length > policy.maxStringLength) {
                        libFail(LibError.ResourceLimit("string length", policy.maxStringLength.toLong(), joined.length.toLong()))
                    }
                    JsValue.Str(joined)
                } else {
                    JsValue.Num(left.toNumber() + right.toNumber())
                }
            "-" -> JsValue.Num(left.toNumber() - right.toNumber())
            "*" -> JsValue.Num(left.toNumber() * right.toNumber())
            "/" -> JsValue.Num(left.toNumber() / right.toNumber())
            "%" -> JsValue.Num(left.toNumber() % right.toNumber())
            "**" -> JsValue.Num(left.toNumber().pow(right.toNumber()))
            "==" -> JsValue.Bool(JsEquality.loose(left, right))
            "!=" -> JsValue.Bool(!JsEquality.loose(left, right))
            "===" -> JsValue.Bool(JsEquality.strict(left, right))
            "!==" -> JsValue.Bool(!JsEquality.strict(left, right))
            "<", "<=", ">", ">=" -> {
                val cmp =
                    if (left is JsValue.Str && right is JsValue.Str) {
                        left.value.compareTo(right.value)
                    } else {
                        val a = left.toNumber()
                        val b = right.toNumber()
                        if (a.isNaN() || b.isNaN()) return JsValue.Bool(false)
                        a.compareTo(b)
                    }
                JsValue.Bool(
                    when (expr.op) {
                        "<" -> cmp < 0
                        "<=" -> cmp <= 0
                        ">" -> cmp > 0
                        else -> cmp >= 0
                    },
                )
            }
            "&" -> JsValue.Num((left.toNumber().toInt() and right.toNumber().toInt()).toDouble())
            "|" -> JsValue.Num((left.toNumber().toInt() or right.toNumber().toInt()).toDouble())
            "^" -> JsValue.Num((left.toNumber().toInt() xor right.toNumber().toInt()).toDouble())
            "<<" -> JsValue.Num((left.toNumber().toInt() shl (right.toNumber().toInt() and 31)).toDouble())
            ">>" -> JsValue.Num((left.toNumber().toInt() shr (right.toNumber().toInt() and 31)).toDouble())
            ">>>" ->
                JsValue.Num(
                    (left.toNumber().toInt().toUInt() shr (right.toNumber().toInt() and 31)).toDouble(),
                )
            else -> libFail(LibError.Unsupported("operator ${expr.op}", expr.op))
        }
    }

    private fun evalAssign(
        expr: JsExpr.Assign,
        env: JsEnv,
    ): JsValue {
        val value =
            if (expr.op == "=") {
                eval(expr.value, env)
            } else {
                val current = eval(expr.target, env)
                val rhs = eval(expr.value, env)
                evalBinary(JsExpr.Binary(expr.op.dropLast(1), JsExpr.Literal(current), JsExpr.Literal(rhs)), env)
            }
        assignTo(expr.target, value, env)
        return value
    }

    private fun assignTo(
        target: JsExpr,
        value: JsValue,
        env: JsEnv,
    ) {
        when (target) {
            is JsExpr.Ident -> {
                if (!env.assign(target.name, value)) env.define(target.name, value)
                if (value is JsValue.HostRef) {
                    env.lookupCallable(value.bindingName)?.let { env.defineCallable(target.name, it) }
                }
            }
            is JsExpr.Member -> {
                val objExpr = target.obj
                if (objExpr is JsExpr.Ident) {
                    val current = env.lookup(objExpr.name)
                    if (current is JsValue.Obj) {
                        env.mutate(objExpr.name, JsValue.Obj(current.entries + (target.name to value)))
                        return
                    }
                }
                libFail(LibError.Unsupported("member assignment on non-object", "assign"))
            }
            is JsExpr.Index -> {
                val objExpr = target.obj
                if (objExpr is JsExpr.Ident) {
                    val current = env.lookup(objExpr.name)
                    val index = eval(target.index, env)
                    when (current) {
                        is JsValue.Arr -> {
                            val i = index.toNumber().toInt()
                            if (i < 0) libFail(LibError.Trap("negative array index", "RangeError"))
                            val items = current.items.toMutableList()
                            while (items.size <= i) items += JsValue.Undefined
                            items[i] = value
                            env.mutate(objExpr.name, JsValue.Arr(items))
                            return
                        }
                        is JsValue.Obj -> {
                            env.mutate(objExpr.name, JsValue.Obj(current.entries + (index.toJsString() to value)))
                            return
                        }
                        else -> Unit
                    }
                }
                libFail(LibError.Unsupported("index assignment on non-container", "assign"))
            }
            else -> libFail(LibError.Trap("invalid assignment target", "ReferenceError"))
        }
    }

    private fun memberValue(
        target: JsValue,
        name: String,
        objExpr: JsExpr,
    ): JsValue {
        if (objExpr is JsExpr.Ident && objExpr.name == "Math") {
            mathConstant(name)?.let { return JsValue.Num(it) }
            if (mathFunction(name) != null) return JsValue.HostRef("Math.$name")
        }
        return when (target) {
            is JsValue.Obj -> target.entries[name] ?: JsValue.Undefined
            is JsValue.Arr ->
                when (name) {
                    "length" -> JsValue.Num(target.items.size.toDouble())
                    else -> JsValue.HostRef("Array.$name")
                }
            is JsValue.Str ->
                when (name) {
                    "length" -> JsValue.Num(target.value.length.toDouble())
                    else -> JsValue.HostRef("String.$name")
                }
            is JsValue.Num -> JsValue.HostRef("Number.$name")
            JsValue.Null, JsValue.Undefined ->
                libFail(LibError.Trap("cannot read property '$name' of ${target.toJsString()}", "TypeError"))
            else -> JsValue.Undefined
        }
    }

    private fun indexValue(
        target: JsValue,
        index: JsValue,
    ): JsValue =
        when (target) {
            is JsValue.Arr -> {
                val i = index.toNumber()
                if (i.isNaN() || i != floor(i)) {
                    JsValue.Undefined
                } else {
                    target.items.getOrNull(i.toInt()) ?: JsValue.Undefined
                }
            }
            is JsValue.Str -> {
                val i = index.toNumber().toInt()
                if (i in target.value.indices) JsValue.Str(target.value[i].toString()) else JsValue.Undefined
            }
            is JsValue.Obj -> target.entries[index.toJsString()] ?: JsValue.Undefined
            JsValue.Null, JsValue.Undefined ->
                libFail(LibError.Trap("cannot index ${target.toJsString()}", "TypeError"))
            else -> JsValue.Undefined
        }

    private fun evalCall(
        expr: JsExpr.Call,
        env: JsEnv,
    ): JsValue {
        burn(4)
        if (callDepth >= policy.maxCallDepth) {
            libFail(LibError.Trap("maximum call depth ${policy.maxCallDepth} exceeded", "RangeError"))
        }
        // Resolve callee name for host/builtin/Math/member dispatch.
        val calleeName = qualifiedName(expr.callee)
        val args = expr.args.map { eval(it, env) }

        if (calleeName != null) {
            env.lookupCallable(calleeName)?.let { return invoke(it, args, env) }
            if (calleeName.startsWith("Math.")) {
                val fn = mathFunction(calleeName.removePrefix("Math."))
                if (fn != null) return fn(args)
            }
        }
        // Method call on a value: arr.map(...), str.toUpperCase(), ...
        if (expr.callee is JsExpr.Member) {
            val receiver = eval(expr.callee.obj, env)
            return callMethod(receiver, expr.callee.name, args, env)
        }
        val callee = eval(expr.callee, env)
        if (callee is JsValue.HostRef) {
            resolveCallable(callee.bindingName, env)?.let { return invoke(it, args, env) }
        }
        libFail(LibError.Trap("value is not a function", "TypeError"))
    }

    private fun qualifiedName(expr: JsExpr): String? =
        when (expr) {
            is JsExpr.Ident -> expr.name
            is JsExpr.Member -> qualifiedName(expr.obj)?.let { "$it.${expr.name}" }
            else -> null
        }

    private fun invoke(
        callable: JsCallable,
        args: List<JsValue>,
        env: JsEnv,
    ): JsValue {
        callDepth++
        try {
            return when (callable) {
                is JsCallable.Host -> callable.binding.invoke(args)
                is JsCallable.Builtin -> callable.f(args)
                is JsCallable.Closure -> {
                    val callEnv = callable.env.child()
                    callable.params.forEachIndexed { index, param ->
                        callEnv.define(param, args.getOrElse(index) { JsValue.Undefined })
                    }
                    callEnv.define("arguments", JsValue.Arr(args))
                    try {
                        execBlock(callable.body, callEnv)
                    } catch (signal: ReturnSignal) {
                        signal.value
                    }
                }
            }
        } finally {
            callDepth--
        }
    }

    private fun callMethod(
        receiver: JsValue,
        name: String,
        args: List<JsValue>,
        env: JsEnv,
    ): JsValue {
        fun callbackArg(): JsCallable {
            val ref =
                args.firstOrNull() as? JsValue.HostRef
                    ?: libFail(LibError.Trap("callback expected", "TypeError"))
            return resolveCallable(ref.bindingName, env)
                ?: libFail(LibError.Trap("callback '${ref.bindingName}' not found", "TypeError"))
        }
        return when (receiver) {
            is JsValue.Arr ->
                when (name) {
                    "length" -> JsValue.Num(receiver.items.size.toDouble())
                    "push" -> JsValue.Num((receiver.items.size + args.size).toDouble())
                    "join" -> JsValue.Str(receiver.items.joinToString(args.firstOrNull()?.toJsString() ?: ",") { it.toJsString() })
                    "indexOf" ->
                        JsValue.Num(
                            receiver.items.indexOfFirst { JsEquality.strict(it, args.firstOrNull() ?: JsValue.Undefined) }.toDouble(),
                        )
                    "includes" -> JsValue.Bool(receiver.items.any { JsEquality.strict(it, args.firstOrNull() ?: JsValue.Undefined) })
                    "slice" -> {
                        val from =
                            (args.getOrNull(0)?.toNumber()?.toInt() ?: 0).let {
                                if (it <
                                    0
                                ) {
                                    maxOf(0, receiver.items.size + it)
                                } else {
                                    it
                                }
                            }
                        val to =
                            (args.getOrNull(1)?.toNumber()?.toInt() ?: receiver.items.size)
                                .let { if (it < 0) receiver.items.size + it else it }
                                .coerceIn(from, receiver.items.size)
                        JsValue.Arr(receiver.items.subList(from, to))
                    }
                    "map" -> {
                        val cb = callbackArg()
                        JsValue.Arr(receiver.items.mapIndexed { i, item -> invoke(cb, listOf(item, JsValue.Num(i.toDouble())), env) })
                    }
                    "filter" -> {
                        val cb = callbackArg()
                        JsValue.Arr(
                            receiver.items.filterIndexed {
                                i,
                                item,
                                ->
                                invoke(cb, listOf(item, JsValue.Num(i.toDouble())), env).truthy
                            },
                        )
                    }
                    "reduce" -> {
                        val cb = callbackArg()
                        var acc = args.getOrNull(1) ?: receiver.items.firstOrNull() ?: JsValue.Undefined
                        val start = if (args.size > 1) 0 else 1
                        for (i in start until receiver.items.size) {
                            acc = invoke(cb, listOf(acc, receiver.items[i], JsValue.Num(i.toDouble())), env)
                        }
                        acc
                    }
                    "forEach" -> {
                        val cb = callbackArg()
                        receiver.items.forEachIndexed { i, item -> invoke(cb, listOf(item, JsValue.Num(i.toDouble())), env) }
                        JsValue.Undefined
                    }
                    "find" -> {
                        val cb = callbackArg()
                        receiver.items.firstOrNull { invoke(cb, listOf(it), env).truthy } ?: JsValue.Undefined
                    }
                    "some" -> {
                        val cb = callbackArg()
                        JsValue.Bool(receiver.items.any { invoke(cb, listOf(it), env).truthy })
                    }
                    "every" -> {
                        val cb = callbackArg()
                        JsValue.Bool(receiver.items.all { invoke(cb, listOf(it), env).truthy })
                    }
                    "concat" -> JsValue.Arr(receiver.items + args.flatMap { if (it is JsValue.Arr) it.items else listOf(it) })
                    "reverse" -> JsValue.Arr(receiver.items.reversed())
                    "sort" -> JsValue.Arr(receiver.items.sortedBy { it.toJsString() })
                    else -> libFail(LibError.Unsupported("Array.$name in fake interpreter", name))
                }
            is JsValue.Str ->
                when (name) {
                    "toUpperCase" -> JsValue.Str(receiver.value.uppercase())
                    "toLowerCase" -> JsValue.Str(receiver.value.lowercase())
                    "trim" -> JsValue.Str(receiver.value.trim())
                    "split" -> {
                        val sep = args.firstOrNull()?.toJsString() ?: ""
                        if (sep.isEmpty()) {
                            JsValue.Arr(receiver.value.map { JsValue.Str(it.toString()) })
                        } else {
                            JsValue.Arr(receiver.value.split(sep).map { JsValue.Str(it) })
                        }
                    }
                    "includes" -> JsValue.Bool(receiver.value.contains(args.firstOrNull()?.toJsString() ?: ""))
                    "startsWith" -> JsValue.Bool(receiver.value.startsWith(args.firstOrNull()?.toJsString() ?: ""))
                    "endsWith" -> JsValue.Bool(receiver.value.endsWith(args.firstOrNull()?.toJsString() ?: ""))
                    "indexOf" -> JsValue.Num(receiver.value.indexOf(args.firstOrNull()?.toJsString() ?: "").toDouble())
                    "slice", "substring" -> {
                        val from = (args.getOrNull(0)?.toNumber()?.toInt() ?: 0).coerceIn(0, receiver.value.length)
                        val to = (args.getOrNull(1)?.toNumber()?.toInt() ?: receiver.value.length).coerceIn(from, receiver.value.length)
                        JsValue.Str(receiver.value.substring(from, to))
                    }
                    "replace" ->
                        JsValue.Str(
                            receiver.value.replaceFirst(
                                args.getOrNull(0)?.toJsString() ?: "",
                                args.getOrNull(1)?.toJsString() ?: "",
                            ),
                        )
                    "repeat" -> {
                        val count = (args.firstOrNull()?.toNumber()?.toInt() ?: 0).coerceAtLeast(0)
                        if (receiver.value.length.toLong() * count > policy.maxStringLength) {
                            libFail(
                                LibError.ResourceLimit(
                                    "string length",
                                    policy.maxStringLength.toLong(),
                                    receiver.value.length.toLong() * count,
                                ),
                            )
                        }
                        JsValue.Str(receiver.value.repeat(count))
                    }
                    "charAt" -> {
                        val i = args.firstOrNull()?.toNumber()?.toInt() ?: 0
                        JsValue.Str(if (i in receiver.value.indices) receiver.value[i].toString() else "")
                    }
                    "charCodeAt" -> {
                        val i = args.firstOrNull()?.toNumber()?.toInt() ?: 0
                        JsValue.Num(if (i in receiver.value.indices) receiver.value[i].code.toDouble() else Double.NaN)
                    }
                    "padStart" ->
                        JsValue.Str(
                            receiver.value.padStart(
                                args.getOrNull(0)?.toNumber()?.toInt() ?: 0,
                                (args.getOrNull(1)?.toJsString() ?: " ").firstOrNull() ?: ' ',
                            ),
                        )
                    else -> libFail(LibError.Unsupported("String.$name in fake interpreter", name))
                }
            is JsValue.Num ->
                when (name) {
                    "toFixed" -> {
                        val digits = (args.firstOrNull()?.toNumber()?.toInt() ?: 0).coerceIn(0, 20)
                        JsValue.Str("%.${digits}f".format(receiver.value))
                    }
                    "toString" -> JsValue.Str(receiver.toJsString())
                    else -> libFail(LibError.Unsupported("Number.$name in fake interpreter", name))
                }
            is JsValue.Obj -> {
                val member = receiver.entries[name]
                if (member is JsValue.HostRef) {
                    env.lookupCallable(member.bindingName)?.let { return invoke(it, args, env) }
                }
                libFail(LibError.Trap("'$name' is not a function", "TypeError"))
            }
            else -> libFail(LibError.Trap("cannot call method '$name'", "TypeError"))
        }
    }
}
