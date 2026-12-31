package com.rotalex.videostudio.core.engine.script

/**
 * Host contract for the script layer: limits, seeded randomness, frame
 * context, runtime values, and the seam where a real JS engine (QuickJS via
 * JNI) could replace the built-in interpreter without changing callers.
 *
 * Determinism rule: a script's only inputs are its source, the
 * [ScriptFrameContext], and the seed. Same inputs, same draw commands, on
 * every machine and every run. Wall-clock time, `Math.random`, and I/O do
 * not exist in this world.
 */

/** Resource limits enforced by the evaluator; every limit fails loudly. */
public data class ScriptLimits(
    public val maxSteps: Long = 2_000_000,
    public val maxCallDepth: Int = 128,
    public val maxDrawCommands: Int = 20_000,
    public val maxArraySize: Int = 65_536,
    public val maxStringChars: Int = 65_536,
    public val maxObjectKeys: Int = 4_096,
    public val maxAllocatedValues: Long = 4_000_000,
) {
    init {
        require(maxSteps >= 1) { "maxSteps must be positive" }
        require(maxCallDepth in 1..4096) { "maxCallDepth out of range" }
        require(maxDrawCommands >= 1) { "maxDrawCommands must be positive" }
        require(maxArraySize >= 1) { "maxArraySize must be positive" }
        require(maxStringChars >= 1) { "maxStringChars must be positive" }
        require(maxObjectKeys >= 1) { "maxObjectKeys must be positive" }
        require(maxAllocatedValues >= 1) { "maxAllocatedValues must be positive" }
    }

    public companion object {
        /** Tight limits for untrusted / model-generated scripts. */
        public fun strict(): ScriptLimits =
            ScriptLimits(
                maxSteps = 200_000,
                maxCallDepth = 64,
                maxDrawCommands = 5_000,
                maxArraySize = 8_192,
                maxStringChars = 8_192,
                maxObjectKeys = 512,
                maxAllocatedValues = 400_000,
            )

        /** Generous limits for first-party preset scripts. */
        public fun relaxed(): ScriptLimits =
            ScriptLimits(
                maxSteps = 20_000_000,
                maxCallDepth = 256,
                maxDrawCommands = 100_000,
                maxArraySize = 262_144,
                maxStringChars = 262_144,
                maxObjectKeys = 16_384,
                maxAllocatedValues = 40_000_000,
            )
    }
}

/**
 * Deterministic xorshift64* RNG. Seeded per frame from (script seed, frame
 * index) so scrubbing to a frame reproduces it exactly, and parallel frame
 * rendering needs no shared state.
 */
public class SeededRng(
    seed: Long,
) {
    private var state: Long = if (seed == 0L) GOLDEN else seed

    /** Next raw 64-bit value. */
    public fun nextLong(): Long {
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        return x * MULTIPLIER
    }

    /** Next double in [0, 1) with 53 bits of precision. */
    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    /** Next double in [min, max). */
    public fun nextRange(
        min: Double,
        max: Double,
    ): Double {
        require(max > min) { "max must exceed min" }
        return min + nextDouble() * (max - min)
    }

    /** Next int in [min, max] inclusive. */
    public fun nextInt(
        min: Int,
        max: Int,
    ): Int {
        require(max >= min) { "max must be at least min" }
        val span = (max.toLong() - min.toLong() + 1)
        return (min + (nextDouble() * span).toLong().coerceAtMost(span - 1)).toInt()
    }

    /** True with probability [p] (clamped to 0..1). */
    public fun nextBoolean(p: Double = 0.5): Boolean = nextDouble() < p.coerceIn(0.0, 1.0)

    /** Picks an element; the list must be non-empty. */
    public fun <T> pick(items: List<T>): T {
        require(items.isNotEmpty()) { "cannot pick from an empty list" }
        return items[nextInt(0, items.size - 1)]
    }

    /** Fisher-Yates shuffle of a copy; the input is untouched. */
    public fun <T> shuffled(items: List<T>): List<T> {
        val copy = items.toMutableList()
        for (i in copy.size - 1 downTo 1) {
            val j = nextInt(0, i)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        return copy
    }

    /** Forks an independent stream derived from the current state and [salt]. */
    public fun fork(salt: Long): SeededRng = SeededRng(nextLong() xor (salt * GOLDEN))

    public companion object {
        private const val GOLDEN: Long = -7046029254386353131L // 0x9E3779B97F4A7C15
        private const val MULTIPLIER: Long = 2685821657736338717L // 0x2545F4914F6CDD1D

        /**
         * Derives the per-frame seed from the script seed and frame index.
         * SplitMix64 finalizer: adjacent frames get decorrelated streams.
         */
        public fun frameSeed(
            scriptSeed: Long,
            frameIndex: Long,
        ): Long {
            var z = scriptSeed + frameIndex * GOLDEN
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }
    }
}

/**
 * Deterministic value noise (1D/2D) for procedural motion: hash-based
 * lattice noise with smoothstep interpolation. Pure function of coordinates
 * and seed; no state, no tables to initialize.
 */
public object ScriptNoise {
    private fun hash(
        seed: Long,
        x: Long,
        y: Long,
    ): Double {
        var h = seed
        h = h xor (x * -7046029254386353131L)
        h = h xor (y * -4658895280553007687L)
        h = (h xor (h ushr 30)) * -7723592293110705685L
        h = (h xor (h ushr 27)) * -4658895280553007687L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun smooth(t: Double): Double = t * t * (3.0 - 2.0 * t)

    /** 1D noise in [0, 1). */
    public fun noise1(
        seed: Long,
        x: Double,
    ): Double {
        val xi = Math.floor(x)
        val frac = x - xi
        val a = hash(seed, xi.toLong(), 0)
        val b = hash(seed, xi.toLong() + 1, 0)
        return a + (b - a) * smooth(frac)
    }

    /** 2D noise in [0, 1). */
    public fun noise2(
        seed: Long,
        x: Double,
        y: Double,
    ): Double {
        val xi = Math.floor(x)
        val yi = Math.floor(y)
        val xf = x - xi
        val yf = y - yi
        val x0 = xi.toLong()
        val y0 = yi.toLong()
        val top = hash(seed, x0, y0) + (hash(seed, x0 + 1, y0) - hash(seed, x0, y0)) * smooth(xf)
        val bottom =
            hash(seed, x0, y0 + 1) +
                (hash(seed, x0 + 1, y0 + 1) - hash(seed, x0, y0 + 1)) * smooth(xf)
        return top + (bottom - top) * smooth(yf)
    }

    /** Fractal Brownian motion over [noise2]; [octaves] is clamped to 1..8. */
    public fun fbm2(
        seed: Long,
        x: Double,
        y: Double,
        octaves: Int,
    ): Double {
        val count = octaves.coerceIn(1, 8)
        var amplitude = 0.5
        var frequency = 1.0
        var sum = 0.0
        var norm = 0.0
        for (octave in 0 until count) {
            sum += amplitude * noise2(seed + octave * 1013904223L, x * frequency, y * frequency)
            norm += amplitude
            amplitude *= 0.5
            frequency *= 2.0
        }
        return sum / norm
    }
}

/** Everything a script may observe about the frame being drawn. */
public data class ScriptFrameContext(
    public val width: Int,
    public val height: Int,
    public val frameIndex: Long,
    public val fps: Double,
    public val durationSeconds: Double,
    public val seed: Long,
    public val params: Map<String, ScriptValue> = emptyMap(),
) {
    init {
        require(width in 1..16384 && height in 1..16384) { "frame size out of range: ${width}x$height" }
        require(frameIndex >= 0) { "frameIndex must be non-negative" }
        require(fps > 0.0 && fps <= 240.0) { "fps out of range: $fps" }
        require(durationSeconds > 0.0) { "durationSeconds must be positive" }
    }

    /** Time of this frame in seconds (`frameIndex / fps`). */
    public val timeSeconds: Double get() = frameIndex / fps

    /** Normalized progress 0..1 across the composition (clamped). */
    public val progress: Double
        get() = (timeSeconds / durationSeconds).coerceIn(0.0, 1.0)

    /** Total frame count implied by fps and duration (rounded). */
    public val totalFrames: Long get() = Math.round(durationSeconds * fps)
}

/** Runtime value of the script language. */
public sealed interface ScriptValue {
    /** The null value. */
    public data object Null : ScriptValue

    /** Boolean value. */
    public data class Bool(
        public val value: Boolean,
    ) : ScriptValue

    /** Numeric value (all numbers are doubles, like JS). */
    public data class Num(
        public val value: Double,
    ) : ScriptValue

    /** String value. */
    public data class Str(
        public val value: String,
    ) : ScriptValue

    /** Mutable array; identity matters for aliasing, equality is by reference. */
    public class Arr(
        public val items: MutableList<ScriptValue>,
    ) : ScriptValue {
        override fun toString(): String = "array(${items.size})"
    }

    /** Mutable string-keyed object; insertion ordered. */
    public class Obj(
        public val fields: LinkedHashMap<String, ScriptValue>,
    ) : ScriptValue {
        override fun toString(): String = "object(${fields.keys})"
    }

    /** Callable value (user function or host builtin). */
    public sealed interface Callable : ScriptValue {
        /** Display name for errors. */
        public val displayName: String

        /** Expected argument count range, for arity errors. */
        public val arity: IntRange
    }

    /** JS-style truthiness: false, null, 0, NaN, and "" are falsy. */
    public fun truthy(): Boolean =
        when (this) {
            Null -> false
            is Bool -> value
            is Num -> value != 0.0 && !value.isNaN()
            is Str -> value.isNotEmpty()
            is Arr, is Obj, is Callable -> true
        }

    /** Short type name for error messages. */
    public val typeName: String
        get() =
            when (this) {
                Null -> "null"
                is Bool -> "boolean"
                is Num -> "number"
                is Str -> "string"
                is Arr -> "array"
                is Obj -> "object"
                is Callable -> "function"
            }

    /** Display form used by string concatenation and `str()`. */
    public fun display(): String =
        when (this) {
            Null -> "null"
            is Bool -> value.toString()
            is Num -> formatScriptNumber(value)
            is Str -> value
            is Arr -> items.joinToString(",", "[", "]") { it.display() }
            is Obj -> fields.entries.joinToString(",", "{", "}") { "${it.key}:${it.value.display()}" }
            is Callable -> "function $displayName()"
        }

    /** Numeric coercion; null when the value has no numeric reading. */
    public fun asNumberOrNull(): Double? =
        when (this) {
            is Num -> value
            is Bool -> if (value) 1.0 else 0.0
            is Str -> value.trim().toDoubleOrNull()
            Null -> 0.0
            is Arr, is Obj, is Callable -> null
        }
}

/** JS-like number formatting: integral values without `.0`, no exponent for moderate sizes. */
public fun formatScriptNumber(value: Double): String =
    when {
        value.isNaN() -> "NaN"
        value == Double.POSITIVE_INFINITY -> "Infinity"
        value == Double.NEGATIVE_INFINITY -> "-Infinity"
        value == Math.floor(value) && Math.abs(value) < 1e15 -> value.toLong().toString()
        else -> value.toString()
    }

/** Result of running a script for one frame. */
public data class ScriptRunResult(
    public val commands: List<DrawCommand>,
    public val stepsUsed: Long,
    public val allocatedValues: Long,
    public val returnValue: ScriptValue,
    public val logs: List<String>,
) {
    /** Command count by type, for QA reports. */
    public fun commandSummary(): Map<String, Int> = DrawCommandAnalysis.countByType(commands)
}

/**
 * Engine seam: anything that can run a script layer for one frame.
 * [ScriptInterpreter] is the built-in implementation; a QuickJS-backed
 * implementation must honor the same contract (below) to be swapped in.
 */
public interface ScriptEngine {
    /** Engine identifier reported in diagnostics, e.g. `builtin` or `quickjs`. */
    public val engineId: String

    /** Parses and statically checks [source]; throws [ScriptException] on problems. */
    public fun compile(source: String): CompiledScript

    /** Runs a compiled script for one frame. */
    public fun run(
        script: CompiledScript,
        context: ScriptFrameContext,
        limits: ScriptLimits,
    ): ScriptRunResult
}

/** A compiled script, cacheable by source hash. */
public interface CompiledScript {
    /** SHA-256 hex of the source (cache key component). */
    public val sourceHash: String

    /** Source length in chars. */
    public val sourceChars: Int

    /** True when a top-level `draw` function exists. */
    public val hasDrawFunction: Boolean
}

/**
 * Contract a future QuickJS/JNI backend must satisfy before it may replace
 * the built-in interpreter. Documented as code so the requirements are
 * testable, not tribal knowledge:
 *
 * 1. No ambient authority: no filesystem, network, timers, `Date`, or
 *    `Math.random`; the host injects exactly the globals the built-in
 *    interpreter injects (see [ScriptGlobals]).
 * 2. Determinism: same source + context + seed => identical draw commands,
 *    byte-for-byte, across runs and processes.
 * 3. Limits: step/time, memory, call-depth, and draw-command caps equivalent
 *    to [ScriptLimits] must abort with a typed error, never hang or OOM.
 * 4. Draw commands cross the boundary as typed values, never as evaluated
 *    strings; colors are ARGB longs.
 * 5. Errors carry line/column and map to [ScriptException] phases.
 * 6. One isolate/context per render job; no state leaks between frames
 *    except through explicit params.
 */
public object QuickJsContract {
    /** Required host globals, identical to the built-in interpreter's. */
    public val REQUIRED_GLOBALS: List<String> = ScriptGlobals.NAMES

    /** Forbidden globals that must be deleted/undefined in the JS context. */
    public val FORBIDDEN_GLOBALS: List<String> = ScriptStaticCheck.FORBIDDEN_GLOBALS.sorted()

    /** Checks a candidate backend's declared capabilities against the contract. */
    public fun verify(capabilities: QuickJsCapabilities): List<String> {
        val problems = ArrayList<String>()
        val missing = REQUIRED_GLOBALS.filter { it !in capabilities.providedGlobals }
        if (missing.isNotEmpty()) problems.add("missing host globals: $missing")
        val leaked = FORBIDDEN_GLOBALS.filter { it in capabilities.providedGlobals }
        if (leaked.isNotEmpty()) problems.add("forbidden globals exposed: $leaked")
        if (!capabilities.deterministic) problems.add("backend does not guarantee determinism")
        if (!capabilities.enforcesStepLimit) problems.add("backend does not enforce a step/time limit")
        if (!capabilities.enforcesMemoryLimit) problems.add("backend does not enforce a memory limit")
        if (!capabilities.typedDrawCommands) problems.add("draw commands must cross as typed values")
        if (!capabilities.isolatedPerJob) problems.add("backend must isolate state per render job")
        return problems
    }
}

/** Declared capabilities of a candidate JS backend, checked by [QuickJsContract.verify]. */
public data class QuickJsCapabilities(
    public val providedGlobals: Set<String>,
    public val deterministic: Boolean,
    public val enforcesStepLimit: Boolean,
    public val enforcesMemoryLimit: Boolean,
    public val typedDrawCommands: Boolean,
    public val isolatedPerJob: Boolean,
)

/** Names of every global the host injects into a script. Single source of truth. */
public object ScriptGlobals {
    public val NAMES: List<String> =
        listOf(
            // Frame context
            "width",
            "height",
            "time",
            "frame",
            "fps",
            "duration",
            "progress",
            "params",
            // Constants
            "PI",
            "TAU",
            // Drawing
            "clear",
            "rect",
            "strokeRect",
            "circle",
            "strokeCircle",
            "ellipse",
            "line",
            "polygon",
            "polyline",
            "arc",
            "text",
            "save",
            "restore",
            "translate",
            "rotate",
            "scale",
            "setAlpha",
            "clipRect",
            // Color
            "rgb",
            "rgba",
            "hexColor",
            "lerpColor",
            // Math
            "sin",
            "cos",
            "tan",
            "asin",
            "acos",
            "atan2",
            "sqrt",
            "abs",
            "floor",
            "ceil",
            "round",
            "min",
            "max",
            "pow",
            "exp",
            "ln",
            "clamp",
            "lerp",
            "mapRange",
            "smoothstep",
            "sign",
            "fract",
            // Random / noise (seeded)
            "rand",
            "randRange",
            "randInt",
            "noise1",
            "noise2",
            "fbm2",
            // Easing
            "easeIn",
            "easeOut",
            "easeInOut",
            "easeOutBack",
            "easeOutElastic",
            // Utility
            "len",
            "push",
            "keys",
            "str",
            "num",
            "typeOf",
            "log",
        )

    /** True when [name] is a host global (scripts may shadow it locally, not redeclare at top level). */
    public fun isGlobal(name: String): Boolean = name in NAMES
}
