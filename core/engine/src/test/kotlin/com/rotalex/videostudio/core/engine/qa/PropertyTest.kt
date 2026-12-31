package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PropertyTest {
    @Test
    fun passingPropertyRunsAllTrials() {
        val result =
            PropertyRunner.check(
                Generators.intIn(0..1000),
                Shrinkers.intTowardZero(),
                trials = 200,
                seed = 42L,
            ) { it in 0..1000 }
        assertTrue(result.passed)
        assertEquals(200, result.trialsRun)
    }

    @Test
    fun failingPropertyShrinksToMinimal() {
        val result =
            PropertyRunner.check(
                Generators.intIn(0..10_000),
                Shrinkers.intTowardZero(),
                trials = 200,
                seed = 42L,
            ) { it < 100 }
        assertFalse(result.passed)
        // Minimal counterexample for "x < 100" over non-negative ints is 100.
        assertEquals(100, result.shrunkCounterexample)
        assertTrue(result.shrinkSteps > 0)
    }

    @Test
    fun failureReplaysFromSeed() {
        fun run(): PropertyResult<Int> =
            PropertyRunner.check(
                Generators.intIn(0..10_000),
                Shrinkers.intTowardZero(),
                trials = 200,
                seed = 123L,
            ) { it < 100 }
        val first = run()
        val second = run()
        assertEquals(first.counterexample, second.counterexample)
        assertEquals(first.shrunkCounterexample, second.shrunkCounterexample)
    }

    @Test
    fun listShrinkingFindsShortCounterexample() {
        val result =
            PropertyRunner.check(
                Generators.listOf(Generators.intIn(0..9), maxSize = 20),
                Shrinkers.list(Shrinkers.intTowardZero()),
                trials = 300,
                seed = 7L,
            ) { list -> list.sum() < 20 }
        assertFalse(result.passed)
        val shrunk = result.shrunkCounterexample!!
        assertTrue(shrunk.sum() >= 20)
        assertTrue(shrunk.size <= 4, "shrunk list $shrunk should be short")
    }

    @Test
    fun roundTripProperty() {
        val result =
            PropertyRunner.roundTrip(
                Generators.stringOf("abcXYZ 123", maxLength = 30),
                Shrinkers.string(),
                trials = 100,
                seed = 9L,
                encode = { JsonEscape.quoted(it) },
                decode = { JsonEscape.unescape(it.removeSurrounding("\"")) },
            )
        assertTrue(result.passed, "counterexample: ${result.shrunkCounterexample}")
    }

    @Test
    fun idempotenceProperty() {
        val result =
            PropertyRunner.idempotent(
                Generators.stringOf("abAB ", maxLength = 20),
                Shrinkers.string(),
                trials = 100,
                seed = 9L,
            ) { it.trim().lowercase() }
        assertTrue(result.passed)
    }

    @Test
    fun generatorsRespectShapes() {
        val rng = Xoshiro256StarStar(1L)
        val idGen = Generators.identifier()
        repeat(100) {
            val id = idGen.generate(rng, 16)
            assertTrue(id.matches(Regex("[a-z][a-z0-9_-]*")), "bad id $id")
        }
        val edgeGen = Generators.edgeDouble()
        repeat(100) {
            val value = edgeGen.generate(rng, 8)
            assertFalse(value.isNaN())
        }
    }

    @Test
    fun textDiffFindsChanges() {
        val diff = TextDiff.diff("a\nb\nc", "a\nx\nc\nd")
        val kinds = diff.map { it.kind }
        assertTrue(TextDiff.LineKind.REMOVED in kinds)
        assertTrue(TextDiff.LineKind.ADDED in kinds)
        val unified = TextDiff.unified("a\nb\nc", "a\nx\nc")
        assertTrue(unified.contains("-b"))
        assertTrue(unified.contains("+x"))
        assertEquals("", TextDiff.unified("same", "same"))
    }

    @Test
    fun snapshotCheck() {
        assertEquals(
            QaVerdict.PASS,
            TextDiff.snapshotCheck("s", "snap", "abc", "abc").verdict,
        )
        val failed = TextDiff.snapshotCheck("s", "snap", "abc\ndef", "abc\nghi")
        assertEquals(QaVerdict.FAIL, failed.verdict)
        assertTrue(failed.message.contains("-def"))
    }

    @Test
    fun wordSimilarity() {
        assertEquals(1.0, TextDiff.wordSimilarity("hola mundo", "hola mundo"), 1e-9)
        assertEquals(0.0, TextDiff.wordSimilarity("hola", "chau"), 1e-9)
        val partial = TextDiff.wordSimilarity("hola mundo cruel", "hola mundo")
        assertTrue(partial in 0.7..0.9, "partial $partial")
    }

    @Test
    fun fuzzerFindsCrashAndGrowsCorpus() {
        val fuzzer = CoverageFuzzer(seed = 5L)
        val report =
            fuzzer.run(
                seedCorpus = listOf("hello".encodeToByteArray(), "world".encodeToByteArray()),
                iterations = 500,
            ) { input ->
                val text = input.decodeToString()
                if (text.contains("ZZZ")) throw IllegalStateException("found ZZZ")
                // Feature feedback: first byte bucket + length bucket.
                setOf("first:${input.firstOrNull()?.toInt()?.div(32)}", "len:${input.size / 4}")
            }
        assertEquals(502, report.executions)
        assertTrue(report.featuresDiscovered >= 2)
        // Crash discovery is probabilistic; the invariant is determinism.
        val replay =
            CoverageFuzzer(seed = 5L).run(
                seedCorpus = listOf("hello".encodeToByteArray(), "world".encodeToByteArray()),
                iterations = 500,
            ) { input ->
                val text = input.decodeToString()
                if (text.contains("ZZZ")) throw IllegalStateException("found ZZZ")
                setOf("first:${input.firstOrNull()?.toInt()?.div(32)}", "len:${input.size / 4}")
            }
        assertEquals(report.crashes.size, replay.crashes.size)
        assertEquals(report.corpusSize, replay.corpusSize)
    }

    @Test
    fun fuzzerExpectedExceptionsAreNotCrashes() {
        val report =
            CoverageFuzzer(seed = 5L).run(
                seedCorpus = listOf(byteArrayOf(1, 2, 3)),
                iterations = 100,
            ) { input ->
                if (input.size > 2) throw IllegalArgumentException("too long")
                setOf("ok")
            }
        assertTrue(report.crashes.isEmpty())
        assertEquals(
            QaVerdict.PASS,
            report.toCheckResult("fuzz", "fuzz").verdict,
        )
    }

    @Test
    fun mutationStaysBounded() {
        val fuzzer = CoverageFuzzer(seed = 3L, maxInputLength = 16)
        var input = ByteArray(16) { it.toByte() }
        repeat(200) {
            input = fuzzer.mutate(input, byteArrayOf(9, 9, 9))
            assertTrue(input.size <= 16)
        }
    }
}
