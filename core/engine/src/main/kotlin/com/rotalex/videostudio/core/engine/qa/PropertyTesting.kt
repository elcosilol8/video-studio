package com.rotalex.videostudio.core.engine.qa

/**
 * Seeded property-based testing and fuzzing primitives (number 97).
 *
 * Generators draw from [Xoshiro256StarStar] so a failing case replays from
 * its seed alone. Shrinking is greedy and bounded: it minimises a failing
 * input toward "simple" values (0, empty, short) while the property keeps
 * failing, which turns a 400-char counterexample into a readable one.
 * The fuzzer mutates a seed corpus deterministically and tracks coverage
 * feedback as a set of caller-supplied feature ids.
 */

public fun interface Generator<T> {
    public fun generate(
        rng: Xoshiro256StarStar,
        sizeHint: Int,
    ): T
}

public object Generators {
    public fun intIn(range: IntRange): Generator<Int> =
        Generator { rng, _ ->
            val span = (range.last.toLong() - range.first.toLong() + 1L)
            require(span in 1..Int.MAX_VALUE) { "range too wide" }
            range.first + rng.nextInt(span.toInt())
        }

    public fun longIn(range: LongRange): Generator<Long> =
        Generator { rng, _ ->
            val span = range.last - range.first
            if (span <= 0L) {
                range.first
            } else {
                range.first +
                    (rng.nextDouble() * (span + 1))
                        .toLong()
                        .coerceAtMost(span)
            }
        }

    public fun doubleIn(range: DoubleRange): Generator<Double> =
        Generator { rng, _ ->
            rng.nextDoubleIn(range)
        }

    /** Doubles biased toward edge cases: 0, ±1, tiny, huge, integers. */
    public fun edgeDouble(): Generator<Double> =
        Generator { rng, _ ->
            when (rng.nextInt(10)) {
                0 -> 0.0
                1 -> -0.0
                2 -> 1.0
                3 -> -1.0
                4 -> Double.MIN_VALUE
                5 -> 1e308
                6 -> rng.nextInt(2001) - 1000.0
                else -> rng.nextDoubleIn(DoubleRange(-1000.0, 1000.0))
            }
        }

    public fun boolean(): Generator<Boolean> = Generator { rng, _ -> rng.nextBoolean() }

    public fun <T> oneOf(values: List<T>): Generator<T> {
        require(values.isNotEmpty()) { "oneOf needs values" }
        return Generator { rng, _ -> values[rng.nextInt(values.size)] }
    }

    public fun <T> weighted(choices: List<Pair<Double, Generator<T>>>): Generator<T> {
        require(choices.isNotEmpty()) { "weighted needs choices" }
        val weights = choices.map { it.first }.toDoubleArray()
        return Generator { rng, size -> choices[rng.weightedIndex(weights)].second.generate(rng, size) }
    }

    public fun <T> listOf(
        element: Generator<T>,
        maxSize: Int = 32,
    ): Generator<List<T>> =
        Generator { rng, size ->
            val count = rng.nextInt(minOf(maxSize, maxOf(1, size)) + 1)
            List(count) { element.generate(rng, size) }
        }

    public fun <T> nonEmptyListOf(
        element: Generator<T>,
        maxSize: Int = 32,
    ): Generator<List<T>> =
        Generator { rng, size ->
            val count = 1 + rng.nextInt(minOf(maxSize, maxOf(1, size)))
            List(count) { element.generate(rng, size) }
        }

    public fun stringOf(
        alphabet: String,
        maxLength: Int = 64,
    ): Generator<String> {
        require(alphabet.isNotEmpty()) { "alphabet must not be empty" }
        return Generator { rng, size ->
            val length = rng.nextInt(minOf(maxLength, maxOf(1, size)) + 1)
            buildString { repeat(length) { append(alphabet[rng.nextInt(alphabet.length)]) } }
        }
    }

    /** Identifier-shaped strings: the shape preset/account ids take. */
    public fun identifier(maxLength: Int = 24): Generator<String> =
        Generator { rng, size ->
            val first = "abcdefghijklmnopqrstuvwxyz"
            val rest = "abcdefghijklmnopqrstuvwxyz0123456789-_"
            val length = 1 + rng.nextInt(minOf(maxLength, maxOf(2, size)))
            buildString {
                append(first[rng.nextInt(first.length)])
                repeat(length - 1) { append(rest[rng.nextInt(rest.length)]) }
            }
        }

    public fun <A, B> pair(
        first: Generator<A>,
        second: Generator<B>,
    ): Generator<Pair<A, B>> = Generator { rng, size -> first.generate(rng, size) to second.generate(rng, size) }

    public fun <T, R> Generator<T>.map(transform: (T) -> R): Generator<R> = Generator { rng, size -> transform(generate(rng, size)) }

    /** Retries until [predicate] holds; bounded so a bad filter fails loudly. */
    public fun <T> Generator<T>.filter(
        predicate: (T) -> Boolean,
        maxAttempts: Int = 100,
    ): Generator<T> =
        Generator { rng, size ->
            repeat(maxAttempts) {
                val candidate = generate(rng, size)
                if (predicate(candidate)) return@Generator candidate
            }
            throw IllegalStateException("generator filter rejected $maxAttempts candidates")
        }

    public fun bytes(maxLength: Int = 256): Generator<ByteArray> =
        Generator { rng, size ->
            val length = rng.nextInt(minOf(maxLength, maxOf(1, size)) + 1)
            ByteArray(length) { rng.nextInt(256).toByte() }
        }

    /** Frame times across a duration, biased to boundaries (0, end, cuts). */
    public fun frameTimeMs(durationMs: Long): Generator<Long> =
        Generator { rng, _ ->
            when (rng.nextInt(8)) {
                0 -> 0L
                1 -> durationMs
                2 -> durationMs / 2
                else -> (rng.nextDouble() * durationMs).toLong()
            }
        }
}

/** Candidate simpler values for shrinking; empty when already minimal. */
public fun interface Shrinker<T> {
    public fun candidates(value: T): List<T>
}

public object Shrinkers {
    public fun intTowardZero(): Shrinker<Int> =
        Shrinker { value ->
            if (value == 0) {
                emptyList()
            } else {
                listOf(0, value / 2, value - if (value > 0) 1 else -1).distinct().filter { it != value }
            }
        }

    public fun longTowardZero(): Shrinker<Long> =
        Shrinker { value ->
            if (value == 0L) {
                emptyList()
            } else {
                listOf(0L, value / 2, value - if (value > 0) 1L else -1L).distinct().filter { it != value }
            }
        }

    public fun doubleTowardZero(): Shrinker<Double> =
        Shrinker { value ->
            if (value == 0.0) {
                emptyList()
            } else {
                listOf(0.0, value / 2.0, value.toLong().toDouble())
                    .distinct()
                    .filter { it != value && !it.isNaN() }
            }
        }

    public fun <T> list(elementShrinker: Shrinker<T>): Shrinker<List<T>> =
        Shrinker { value ->
            if (value.isEmpty()) {
                emptyList()
            } else {
                val candidates = mutableListOf<List<T>>()
                candidates += emptyList<T>()
                if (value.size > 1) {
                    candidates += value.subList(0, value.size / 2)
                    candidates += value.subList(value.size / 2, value.size)
                }
                for (i in value.indices) {
                    candidates += value.filterIndexed { index, _ -> index != i }
                }
                for (i in value.indices) {
                    for (shrunk in elementShrinker.candidates(value[i])) {
                        candidates += value.mapIndexed { index, item -> if (index == i) shrunk else item }
                    }
                }
                candidates.distinct().filter { it != value }
            }
        }

    public fun string(): Shrinker<String> =
        Shrinker { value ->
            if (value.isEmpty()) {
                emptyList()
            } else {
                val candidates = mutableListOf("", value.substring(0, value.length / 2))
                if (value.length > 1) candidates += value.dropLast(1)
                if (value.any { it != 'a' }) candidates += "a".repeat(value.length)
                candidates.distinct().filter { it != value }
            }
        }
}

public data class PropertyResult<T>(
    val passed: Boolean,
    val trialsRun: Int,
    val seed: Long,
    val counterexample: T?,
    val shrunkCounterexample: T?,
    val failureMessage: String,
    val shrinkSteps: Int,
) {
    public fun toCheckResult(
        id: String,
        title: String,
    ): CheckResult =
        if (passed) {
            CheckResult.pass(
                id,
                title,
                listOf(
                    Measurement("trials", trialsRun.toDouble()),
                    Measurement("seed", seed.toDouble()),
                ),
            )
        } else {
            CheckResult.fail(
                id,
                title,
                "counterexample (seed=$seed): $shrunkCounterexample — $failureMessage",
                Severity.HIGH,
                listOf(Measurement("trialsBeforeFailure", trialsRun.toDouble())),
                mapOf(
                    "seed" to seed.toString(),
                    "originalCounterexample" to counterexample.toString(),
                    "shrunkCounterexample" to shrunkCounterexample.toString(),
                ),
            )
        }
}

public object PropertyRunner {
    /**
     * Runs [property] over generated inputs. The size hint grows with the
     * trial index so early trials are small/fast and later ones stress.
     * A thrown exception is a failure with the exception as the message.
     */
    public fun <T> check(
        generator: Generator<T>,
        shrinker: Shrinker<T>? = null,
        trials: Int = 200,
        seed: Long = 42L,
        maxShrinkSteps: Int = 200,
        property: (T) -> Boolean,
    ): PropertyResult<T> {
        require(trials > 0) { "trials must be positive" }
        val rng = Xoshiro256StarStar(seed)
        for (trial in 0 until trials) {
            val sizeHint = 1 + (trial * 64 / trials)
            val input = generator.generate(rng, sizeHint)
            val failure = failureOf(input, property)
            if (failure != null) {
                var current = input
                var steps = 0
                if (shrinker != null) {
                    var improved = true
                    while (improved && steps < maxShrinkSteps) {
                        improved = false
                        for (candidate in shrinker.candidates(current)) {
                            if (steps >= maxShrinkSteps) break
                            steps++
                            if (failureOf(candidate, property) != null) {
                                current = candidate
                                improved = true
                                break
                            }
                        }
                    }
                }
                return PropertyResult(
                    passed = false,
                    trialsRun = trial + 1,
                    seed = seed,
                    counterexample = input,
                    shrunkCounterexample = current,
                    failureMessage = failureOf(current, property) ?: failure,
                    shrinkSteps = steps,
                )
            }
        }
        return PropertyResult(true, trials, seed, null, null, "", 0)
    }

    private fun <T> failureOf(
        input: T,
        property: (T) -> Boolean,
    ): String? =
        try {
            if (property(input)) null else "property returned false"
        } catch (t: Throwable) {
            "${t::class.simpleName}: ${t.message}"
        }

    /** Round-trip property helper: decode(encode(x)) == x. */
    public fun <T, E> roundTrip(
        generator: Generator<T>,
        shrinker: Shrinker<T>? = null,
        trials: Int = 200,
        seed: Long = 42L,
        encode: (T) -> E,
        decode: (E) -> T,
    ): PropertyResult<T> =
        check(generator, shrinker, trials, seed) { input ->
            decode(encode(input)) == input
        }

    /** Idempotence helper: f(f(x)) == f(x) (normalisers, sanitisers). */
    public fun <T> idempotent(
        generator: Generator<T>,
        shrinker: Shrinker<T>? = null,
        trials: Int = 200,
        seed: Long = 42L,
        function: (T) -> T,
    ): PropertyResult<T> =
        check(generator, shrinker, trials, seed) { input ->
            function(function(input)) == function(input)
        }
}

/**
 * Deterministic coverage-guided fuzzer over byte inputs. The target returns
 * the set of feature ids it exercised (branches, states, error codes);
 * inputs that discover new features join the corpus. Crashes (exceptions
 * not in [expectedExceptions]) are recorded with their exact bytes.
 */
public class CoverageFuzzer(
    private val seed: Long = 99L,
    private val maxInputLength: Int = 4096,
) {
    public data class Crash(
        val input: ByteArray,
        val exceptionName: String,
        val message: String,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Crash && input.contentEquals(other.input) && exceptionName == other.exceptionName

        override fun hashCode(): Int = 31 * input.contentHashCode() + exceptionName.hashCode()
    }

    public data class FuzzReport(
        val executions: Int,
        val corpusSize: Int,
        val featuresDiscovered: Int,
        val crashes: List<Crash>,
        val timeouts: Int,
    ) {
        public fun toCheckResult(
            id: String,
            title: String,
        ): CheckResult =
            if (crashes.isEmpty()) {
                CheckResult.pass(
                    id,
                    title,
                    listOf(
                        Measurement("executions", executions.toDouble()),
                        Measurement("featuresDiscovered", featuresDiscovered.toDouble()),
                        Measurement("corpusSize", corpusSize.toDouble()),
                    ),
                )
            } else {
                CheckResult.fail(
                    id,
                    title,
                    "${crashes.size} crashing inputs, first: ${crashes.first().exceptionName} " +
                        "on ${crashes.first().input.size} bytes",
                    Severity.CRITICAL,
                    listOf(Measurement("crashes", crashes.size.toDouble(), "", "== 0", false)),
                )
            }
    }

    private val rng = Xoshiro256StarStar(seed)

    /** One mutation step: bit flip, byte set, insert, delete, splice, arithmetic. */
    public fun mutate(
        input: ByteArray,
        donor: ByteArray? = null,
    ): ByteArray {
        if (input.isEmpty()) return byteArrayOf(rng.nextInt(256).toByte())
        val out = input.copyOf()
        return when (rng.nextInt(6)) {
            0 -> {
                val i = rng.nextInt(out.size)
                out[i] = (out[i].toInt() xor (1 shl rng.nextInt(8))).toByte()
                out
            }
            1 -> {
                out[rng.nextInt(out.size)] = rng.nextInt(256).toByte()
                out
            }
            2 -> {
                if (out.size >= maxInputLength) return out
                val at = rng.nextInt(out.size + 1)
                val inserted = ByteArray(out.size + 1)
                System.arraycopy(out, 0, inserted, 0, at)
                inserted[at] = rng.nextInt(256).toByte()
                System.arraycopy(out, at, inserted, at + 1, out.size - at)
                inserted
            }
            3 -> {
                if (out.size <= 1) return out
                val at = rng.nextInt(out.size)
                out.filterIndexed { index, _ -> index != at }.toByteArray()
            }
            4 -> {
                val i = rng.nextInt(out.size)
                val delta = rng.nextInt(35) - 17
                out[i] = (out[i] + delta).toByte()
                out
            }
            else -> {
                if (donor == null || donor.isEmpty()) {
                    out
                } else {
                    val cutA = rng.nextInt(out.size)
                    val cutB = rng.nextInt(donor.size)
                    val spliced = out.copyOfRange(0, cutA) + donor.copyOfRange(cutB, donor.size)
                    if (spliced.size > maxInputLength) spliced.copyOf(maxInputLength) else spliced
                }
            }
        }
    }

    public fun run(
        seedCorpus: List<ByteArray>,
        iterations: Int,
        expectedExceptions: Set<String> = setOf("IllegalArgumentException"),
        target: (ByteArray) -> Set<String>,
    ): FuzzReport {
        require(seedCorpus.isNotEmpty()) { "seed corpus must not be empty" }
        require(iterations > 0) { "iterations must be positive" }
        val corpus = seedCorpus.map { it.copyOf() }.toMutableList()
        val seenFeatures = mutableSetOf<String>()
        val crashes = mutableListOf<Crash>()
        val crashHashes = mutableSetOf<Long>()
        var executions = 0

        fun execute(input: ByteArray) {
            executions++
            try {
                val features = target(input.copyOf())
                val fresh = features - seenFeatures
                if (fresh.isNotEmpty()) {
                    seenFeatures += fresh
                    corpus += input.copyOf()
                }
            } catch (t: Throwable) {
                val name = t::class.simpleName ?: "Throwable"
                if (name !in expectedExceptions) {
                    val hash = ContentHash.fnv1a64(input)
                    if (crashHashes.add(hash)) {
                        crashes += Crash(input.copyOf(), name, t.message ?: "")
                    }
                }
            }
        }

        for (seedInput in seedCorpus) execute(seedInput)
        repeat(iterations) {
            val base = corpus[rng.nextInt(corpus.size)]
            val donor = corpus[rng.nextInt(corpus.size)]
            var mutated = base
            val mutationRounds = 1 + rng.nextInt(4)
            repeat(mutationRounds) { mutated = mutate(mutated, donor) }
            execute(mutated)
        }
        return FuzzReport(executions, corpus.size, seenFeatures.size, crashes, 0)
    }
}

/** Myers diff for text snapshots (manifests, captions, DSL output). */
public object TextDiff {
    public enum class LineKind { CONTEXT, ADDED, REMOVED }

    public data class DiffLine(
        val kind: LineKind,
        val text: String,
        val oldLine: Int,
        val newLine: Int,
    )

    /**
     * Line diff via LCS dynamic programming with a size guard; snapshot
     * files in this project are small, and exactness beats cleverness here.
     */
    public fun diff(
        oldText: String,
        newText: String,
    ): List<DiffLine> {
        val oldLines = oldText.lines()
        val newLines = newText.lines()
        require(oldLines.size * newLines.size <= 4_000_000) {
            "diff input too large (${oldLines.size}x${newLines.size}); compare hashes instead"
        }
        val lcs = Array(oldLines.size + 1) { IntArray(newLines.size + 1) }
        for (i in oldLines.size - 1 downTo 0) {
            for (j in newLines.size - 1 downTo 0) {
                lcs[i][j] =
                    if (oldLines[i] == newLines[j]) {
                        lcs[i + 1][j + 1] + 1
                    } else {
                        maxOf(lcs[i + 1][j], lcs[i][j + 1])
                    }
            }
        }
        val out = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < oldLines.size && j < newLines.size) {
            when {
                oldLines[i] == newLines[j] -> {
                    out += DiffLine(LineKind.CONTEXT, oldLines[i], i + 1, j + 1)
                    i++
                    j++
                }
                lcs[i + 1][j] >= lcs[i][j + 1] -> {
                    out += DiffLine(LineKind.REMOVED, oldLines[i], i + 1, j + 1)
                    i++
                }
                else -> {
                    out += DiffLine(LineKind.ADDED, newLines[j], i + 1, j + 1)
                    j++
                }
            }
        }
        while (i < oldLines.size) {
            out += DiffLine(LineKind.REMOVED, oldLines[i], i + 1, j + 1)
            i++
        }
        while (j < newLines.size) {
            out += DiffLine(LineKind.ADDED, newLines[j], i + 1, j + 1)
            j++
        }
        return out
    }

    /** Unified-diff rendering with [context] lines around each change hunk. */
    public fun unified(
        oldText: String,
        newText: String,
        context: Int = 3,
        label: String = "snapshot",
    ): String {
        val lines = diff(oldText, newText)
        if (lines.all { it.kind == LineKind.CONTEXT }) return ""
        val keep = BooleanArray(lines.size)
        for (index in lines.indices) {
            if (lines[index].kind != LineKind.CONTEXT) {
                for (k in maxOf(0, index - context)..minOf(lines.size - 1, index + context)) {
                    keep[k] = true
                }
            }
        }
        return buildString {
            appendLine("--- $label (expected)")
            appendLine("+++ $label (actual)")
            var inGap = false
            for (index in lines.indices) {
                if (!keep[index]) {
                    if (!inGap) appendLine("@@ ... @@")
                    inGap = true
                    continue
                }
                inGap = false
                val line = lines[index]
                val prefix =
                    when (line.kind) {
                        LineKind.CONTEXT -> " "
                        LineKind.ADDED -> "+"
                        LineKind.REMOVED -> "-"
                    }
                appendLine(prefix + line.text)
            }
        }.trimEnd()
    }

    /** Snapshot check: exact match or a readable diff in the failure. */
    public fun snapshotCheck(
        id: String,
        title: String,
        expected: String,
        actual: String,
    ): CheckResult =
        if (expected == actual) {
            CheckResult.pass(id, title)
        } else {
            val diffText = unified(expected, actual, label = id)
            CheckResult.fail(
                id,
                title,
                "snapshot differs:\n" + diffText.lines().take(40).joinToString("\n"),
                Severity.HIGH,
                evidence =
                    mapOf(
                        "expectedSha256" to ContentHash.sha256Hex(expected),
                        "actualSha256" to ContentHash.sha256Hex(actual),
                    ),
            )
        }

    /** Word-level similarity (Dice coefficient over word multisets), 0..1. */
    public fun wordSimilarity(
        a: String,
        b: String,
    ): Double {
        fun words(text: String): Map<String, Int> =
            text
                .lowercase()
                .split(Regex("[^a-z0-9áéíóúñü]+"))
                .filter { it.isNotEmpty() }
                .groupingBy { it }
                .eachCount()
        val wordsA = words(a)
        val wordsB = words(b)
        val totalA = wordsA.values.sum()
        val totalB = wordsB.values.sum()
        if (totalA == 0 && totalB == 0) return 1.0
        if (totalA == 0 || totalB == 0) return 0.0
        var overlap = 0
        for ((word, count) in wordsA) overlap += minOf(count, wordsB[word] ?: 0)
        return 2.0 * overlap / (totalA + totalB)
    }
}
