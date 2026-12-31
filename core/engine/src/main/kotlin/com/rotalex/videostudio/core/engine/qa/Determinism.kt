package com.rotalex.videostudio.core.engine.qa

/**
 * Determinism toolkit (number 97).
 *
 * The render engine promises: same inputs + same seed + same frame time =>
 * same bytes, on any machine, in any evaluation order. This file provides
 * the primitives that promise is tested with:
 *  - seeded RNGs with published, stable algorithms (SplitMix64, xoshiro256**),
 *  - content hashing (FNV-1a for speed, SHA-256 for identity),
 *  - canonical serialisation so equal values hash equally regardless of
 *    map iteration order or float formatting,
 *  - repeat-run and seek-purity checkers that turn "is it deterministic?"
 *    into a [CheckResult] instead of an opinion.
 */

/** SplitMix64: tiny, fast, fully specified; ideal for seeding other RNGs. */
public class SplitMix64(
    seed: Long,
) {
    private var state: Long = seed

    public fun nextLong(): Long {
        state += GOLDEN_GAMMA
        var z = state
        z = (z xor (z ushr 30)) * MIX_A
        z = (z xor (z ushr 27)) * MIX_B
        return z xor (z ushr 31)
    }

    public fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        // Rejection sampling avoids modulo bias; deterministic for a given seed.
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound)
        while (true) {
            val v = nextLong() ushr 1
            if (v < limit) return (v % bound).toInt()
        }
    }

    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    public fun nextBoolean(): Boolean = (nextLong() and 1L) == 1L

    /** Forks an independent stream; the parent advances by one step. */
    public fun fork(): SplitMix64 = SplitMix64(nextLong())

    public companion object {
        private const val GOLDEN_GAMMA: Long = -7046029254386353131L // 0x9E3779B97F4A7C15
        private const val MIX_A: Long = -4658895280553007687L // 0xBF58476D1CE4E5B9
        private const val MIX_B: Long = -7723592293110705685L // 0x94D049BB133111EB

        /** One-shot hash of a seed + stream index (per-preset/per-frame streams). */
        public fun streamSeed(
            masterSeed: Long,
            streamIndex: Long,
        ): Long {
            val rng = SplitMix64(masterSeed xor (streamIndex * GOLDEN_GAMMA))
            return rng.nextLong()
        }
    }
}

/**
 * xoshiro256** seeded from SplitMix64. Period 2^256-1, passes BigCrush;
 * used where a scene needs many random draws per frame.
 */
public class Xoshiro256StarStar(
    seed: Long,
) {
    private val s = LongArray(4)

    init {
        val sm = SplitMix64(seed)
        for (i in 0 until 4) s[i] = sm.nextLong()
        if (s.all { it == 0L }) s[0] = 1L
    }

    public fun nextLong(): Long {
        val result = rotl(s[1] * 5, 7) * 9
        val t = s[1] shl 17
        s[2] = s[2] xor s[0]
        s[3] = s[3] xor s[1]
        s[1] = s[1] xor s[2]
        s[0] = s[0] xor s[3]
        s[2] = s[2] xor t
        s[3] = rotl(s[3], 45)
        return result
    }

    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    public fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound)
        while (true) {
            val v = nextLong() ushr 1
            if (v < limit) return (v % bound).toInt()
        }
    }

    public fun nextBoolean(): Boolean = (nextLong() and 1L) == 1L

    public fun nextDoubleIn(range: DoubleRange): Double = range.min + nextDouble() * range.span

    /** Fisher-Yates shuffle of a copy; input untouched. */
    public fun <T> shuffled(input: List<T>): List<T> {
        val out = input.toMutableList()
        for (i in out.size - 1 downTo 1) {
            val j = nextInt(i + 1)
            val tmp = out[i]
            out[i] = out[j]
            out[j] = tmp
        }
        return out
    }

    /** Weighted pick; weights must be non-negative with a positive sum. */
    public fun weightedIndex(weights: DoubleArray): Int {
        require(weights.isNotEmpty()) { "weights must not be empty" }
        var total = 0.0
        for (w in weights) {
            require(w >= 0.0 && !w.isNaN()) { "weights must be non-negative numbers" }
            total += w
        }
        require(total > 0.0) { "weights must sum to a positive value" }
        var ticket = nextDouble() * total
        for (i in weights.indices) {
            ticket -= weights[i]
            if (ticket < 0.0) return i
        }
        return weights.size - 1
    }

    private fun rotl(
        x: Long,
        k: Int,
    ): Long = (x shl k) or (x ushr (64 - k))
}

/** Content hashing: fast non-crypto for caches, SHA-256 for identity. */
public object ContentHash {
    private const val FNV_OFFSET: Long = -3750763034362895579L // 0xcbf29ce484222325
    private const val FNV_PRIME: Long = 1099511628211L // 0x100000001b3

    public fun fnv1a64(bytes: ByteArray): Long {
        var hash = FNV_OFFSET
        for (b in bytes) {
            hash = hash xor (b.toLong() and 0xFF)
            hash *= FNV_PRIME
        }
        return hash
    }

    public fun fnv1a64(text: String): Long = fnv1a64(text.encodeToByteArray())

    public fun fnv1a64(ints: IntArray): Long {
        var hash = FNV_OFFSET
        for (v in ints) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                hash = hash xor ((v ushr shift) and 0xFF).toLong()
                hash *= FNV_PRIME
            }
        }
        return hash
    }

    public fun fnv1a64(longs: LongArray): Long {
        var hash = FNV_OFFSET
        for (v in longs) {
            for (shift in 0..56 step 8) {
                hash = hash xor ((v ushr shift) and 0xFF)
                hash *= FNV_PRIME
            }
        }
        return hash
    }

    /** Combines hashes order-sensitively (a,b) != (b,a). */
    public fun combine(vararg hashes: Long): Long {
        var acc = FNV_OFFSET
        for (h in hashes) {
            acc = acc xor h
            acc *= FNV_PRIME
            acc = acc xor (acc ushr 29)
        }
        return acc
    }

    /** Combines hashes order-insensitively, for set-like inputs. */
    public fun combineUnordered(hashes: Collection<Long>): Long {
        var xor = 0L
        var sum = 0L
        for (h in hashes) {
            val mixed = SplitMix64(h).nextLong()
            xor = xor xor mixed
            sum += mixed
        }
        return combine(xor, sum, hashes.size.toLong())
    }

    public fun sha256Hex(bytes: ByteArray): String {
        val digest =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    public fun sha256Hex(text: String): String = sha256Hex(text.encodeToByteArray())

    /** Short stable fingerprint for logs/UI: first 12 hex chars of SHA-256. */
    public fun fingerprint(text: String): String = sha256Hex(text).substring(0, 12)

    public fun hex64(value: Long): String = "%016x".format(value)
}

/**
 * Canonical serialisation: the same logical value always produces the same
 * string. Maps are key-sorted, doubles use raw bits (so -0.0 != 0.0 and NaN
 * payloads are visible), strings are length-prefixed so concatenation is
 * unambiguous. This is the input to golden/cache identity hashes.
 */
public object Canonical {
    public fun of(value: Any?): String =
        when (value) {
            null -> "null"
            is Boolean -> if (value) "true" else "false"
            is Int -> "i$value"
            is Long -> "l$value"
            is Double -> "d" + value.toRawBits().toString(16)
            is Float -> "f" + value.toRawBits().toString(16)
            is String -> "s${value.length}:$value"
            is Enum<*> -> "e${value::class.simpleName}.${value.name}"
            is List<*> -> value.joinToString(",", "list[", "]") { of(it) }
            is Set<*> -> value.map { of(it) }.sorted().joinToString(",", "set[", "]")
            is Map<*, *> ->
                value.entries
                    .map { of(it.key) to of(it.value) }
                    .sortedBy { it.first }
                    .joinToString(",", "map{", "}") { "${it.first}=${it.second}" }
            is IntArray -> value.joinToString(",", "ints[", "]")
            is LongArray -> value.joinToString(",", "longs[", "]")
            is DoubleArray -> value.joinToString(",", "doubles[", "]") { it.toRawBits().toString(16) }
            is ByteArray -> "bytes[" + value.joinToString("") { "%02x".format(it) } + "]"
            else -> "obj${value::class.qualifiedName}:$value"
        }

    public fun hashOf(value: Any?): Long = ContentHash.fnv1a64(of(value))

    public fun shaOf(value: Any?): String = ContentHash.sha256Hex(of(value))

    /**
     * Quantised double canonicalisation for values that pass through float
     * pipelines: rounds to [decimals] so 0.30000000000000004 == 0.3.
     */
    public fun ofQuantised(
        value: Double,
        decimals: Int,
    ): String = "q" + QaMath.formatFixed(value, decimals)
}

/** Outcome of running the same computation several times. */
public data class RepeatRunResult(
    val runs: Int,
    val distinctHashes: Int,
    val hashes: List<Long>,
    val verdict: QaVerdict,
) {
    public val deterministic: Boolean get() = distinctHashes == 1
}

public object DeterminismChecks {
    /**
     * Runs [block] [runs] times, hashing each result canonically. Any
     * divergence is a FAIL: wall-clock reads, unseeded RNG, hash-map order
     * and thread races all surface here.
     */
    public fun <T> repeatRun(
        runs: Int = 5,
        block: (runIndex: Int) -> T,
    ): RepeatRunResult {
        require(runs >= 2) { "need at least 2 runs to compare" }
        val hashes = (0 until runs).map { Canonical.hashOf(block(it)) }
        val distinct = hashes.toSet().size
        return RepeatRunResult(
            runs,
            distinct,
            hashes,
            if (distinct == 1) QaVerdict.PASS else QaVerdict.FAIL,
        )
    }

    public fun <T> repeatRunCheck(
        id: String,
        title: String,
        runs: Int = 5,
        block: (Int) -> T,
    ): CheckResult {
        val result = repeatRun(runs, block)
        return if (result.deterministic) {
            CheckResult.pass(id, title, listOf(Measurement("distinctHashes", 1.0)))
        } else {
            CheckResult.fail(
                id,
                title,
                "non-deterministic: ${result.distinctHashes} distinct hashes over ${result.runs} runs",
                Severity.CRITICAL,
                listOf(Measurement("distinctHashes", result.distinctHashes.toDouble(), "", "== 1", false)),
                mapOf("hashes" to result.hashes.joinToString(",") { ContentHash.hex64(it) }),
            )
        }
    }

    /**
     * Seek purity: evaluating frame times in a shuffled order must give the
     * same per-time hashes as evaluating them in order. This is the contract
     * that makes scrubbing, chunked rendering and caching sound.
     */
    public fun <T> seekPurity(
        timesMs: List<Long>,
        seed: Long = 42L,
        evaluate: (timeMs: Long) -> T,
    ): CheckResult {
        require(timesMs.isNotEmpty()) { "times must not be empty" }
        val inOrder = timesMs.associateWith { Canonical.hashOf(evaluate(it)) }
        val shuffled = Xoshiro256StarStar(seed).shuffled(timesMs)
        val mismatches = mutableListOf<Long>()
        for (t in shuffled) {
            if (Canonical.hashOf(evaluate(t)) != inOrder[t]) mismatches += t
        }
        // Re-evaluating the first time again catches hidden mutable state.
        val first = timesMs.first()
        if (Canonical.hashOf(evaluate(first)) != inOrder[first]) mismatches += first
        return if (mismatches.isEmpty()) {
            CheckResult.pass(
                "seek-purity",
                "seek(t) purity",
                listOf(Measurement("timesChecked", timesMs.size.toDouble())),
            )
        } else {
            CheckResult.fail(
                "seek-purity",
                "seek(t) purity",
                "order-dependent results at times ${mismatches.distinct()}",
                Severity.CRITICAL,
                evidence = mapOf("mismatchTimesMs" to mismatches.distinct().joinToString(",")),
            )
        }
    }

    /**
     * Chunk-boundary invariance: rendering [0,total) in one pass vs in chunks
     * of [chunkSize] must agree per frame. Catches state leaking across
     * chunk boundaries in the scheduler.
     */
    public fun <T> chunkInvariance(
        totalFrames: Int,
        chunkSize: Int,
        renderFrame: (frameIndex: Int) -> T,
    ): CheckResult {
        require(totalFrames > 0 && chunkSize > 0) { "sizes must be positive" }
        val whole = (0 until totalFrames).map { Canonical.hashOf(renderFrame(it)) }
        val chunked = ArrayList<Long>(totalFrames)
        var start = 0
        while (start < totalFrames) {
            val end = minOf(start + chunkSize, totalFrames)
            // Simulate a fresh worker per chunk: evaluate the chunk in reverse
            // first (warm-up pollution), then in order for the record.
            for (i in end - 1 downTo start) renderFrame(i)
            for (i in start until end) chunked += Canonical.hashOf(renderFrame(i))
            start = end
        }
        val firstDiff = whole.indices.firstOrNull { whole[it] != chunked[it] }
        return if (firstDiff == null) {
            CheckResult.pass(
                "chunk-invariance",
                "chunk-boundary invariance",
                listOf(Measurement("framesChecked", totalFrames.toDouble())),
            )
        } else {
            CheckResult.fail(
                "chunk-invariance",
                "chunk-boundary invariance",
                "frame $firstDiff differs when rendered in chunks of $chunkSize",
                Severity.CRITICAL,
                evidence =
                    mapOf(
                        "wholeHash" to ContentHash.hex64(whole[firstDiff]),
                        "chunkedHash" to ContentHash.hex64(chunked[firstDiff]),
                    ),
            )
        }
    }

    /**
     * Float reproducibility audit: flags values that are NaN, infinite, or
     * denormal — all three behave differently across JIT tiers and CPUs.
     */
    public fun floatAudit(
        id: String,
        title: String,
        values: DoubleArray,
    ): CheckResult {
        var nan = 0
        var inf = 0
        var denormal = 0
        var negativeZero = 0
        for (v in values) {
            when {
                v.isNaN() -> nan++
                v.isInfinite() -> inf++
                v != 0.0 && kotlin.math.abs(v) < 2.2250738585072014e-308 -> denormal++
                v == 0.0 && v.toRawBits() != 0L -> negativeZero++
            }
        }
        val bad = nan + inf + denormal
        val measurements =
            listOf(
                Measurement("nanCount", nan.toDouble(), "", "== 0", nan == 0),
                Measurement("infCount", inf.toDouble(), "", "== 0", inf == 0),
                Measurement("denormalCount", denormal.toDouble(), "", "== 0", denormal == 0),
                Measurement("negativeZeroCount", negativeZero.toDouble()),
            )
        return when {
            bad > 0 ->
                CheckResult.fail(
                    id,
                    title,
                    "non-portable floats: nan=$nan inf=$inf denormal=$denormal",
                    Severity.HIGH,
                    measurements,
                )
            negativeZero > 0 ->
                CheckResult(
                    id,
                    title,
                    QaVerdict.WARN,
                    Severity.LOW,
                    "$negativeZero negative-zero values (hash-visible, render-invisible)",
                    measurements,
                )
            else -> CheckResult.pass(id, title, measurements)
        }
    }

    /**
     * Order-independence of a reduction: folding [values] in seeded shuffles
     * must give the same hash. Catches float summation order dependence.
     */
    public fun <T> reductionOrderIndependence(
        values: List<T>,
        trials: Int = 8,
        seed: Long = 7L,
        reduce: (List<T>) -> Double,
    ): CheckResult {
        require(values.size >= 2) { "need at least 2 values" }
        val baseline = reduce(values)
        val rng = Xoshiro256StarStar(seed)
        var worstDelta = 0.0
        repeat(trials) {
            val shuffled = rng.shuffled(values)
            val delta = kotlin.math.abs(reduce(shuffled) - baseline)
            if (delta > worstDelta) worstDelta = delta
        }
        return if (worstDelta == 0.0) {
            CheckResult.pass("reduction-order", "reduction order independence")
        } else {
            CheckResult.fail(
                "reduction-order",
                "reduction order independence",
                "reduction varies by up to $worstDelta with input order; " +
                    "use a fixed tree reduction or Kahan summation",
                Severity.HIGH,
                listOf(Measurement("worstDelta", worstDelta, "", "== 0", false)),
            )
        }
    }

    /** Kahan compensated summation: the standard fix for order-sensitive sums. */
    public fun kahanSum(values: DoubleArray): Double {
        var sum = 0.0
        var compensation = 0.0
        for (v in values) {
            val y = v - compensation
            val t = sum + y
            compensation = (t - sum) - y
            sum = t
        }
        return sum
    }

    /** Fixed pairwise tree reduction: same result regardless of caller order after sort. */
    public fun treeSum(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        var level = values.copyOf()
        var size = level.size
        while (size > 1) {
            val half = (size + 1) / 2
            val next = DoubleArray(half)
            for (i in 0 until half) {
                val a = level[2 * i]
                val b = if (2 * i + 1 < size) level[2 * i + 1] else 0.0
                next[i] = a + b
            }
            level = next
            size = half
        }
        return level[0]
    }
}

/**
 * A seeded, replayable source of "random" test data with named sub-streams,
 * so adding a draw in one place does not reshuffle every other fixture.
 */
public class SeedBank(
    private val masterSeed: Long,
) {
    private val streams = mutableMapOf<String, Xoshiro256StarStar>()

    public fun stream(name: String): Xoshiro256StarStar =
        streams.getOrPut(name) {
            Xoshiro256StarStar(SplitMix64.streamSeed(masterSeed, ContentHash.fnv1a64(name)))
        }

    public fun streamNames(): Set<String> = streams.keys.toSet()

    /** Derives a child bank (e.g. per-suite) without consuming parent draws. */
    public fun child(name: String): SeedBank = SeedBank(SplitMix64.streamSeed(masterSeed, ContentHash.fnv1a64("child:$name")))
}
