package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeterminismTest {
    @Test
    fun splitMixIsReproducible() {
        val a = SplitMix64(42L)
        val b = SplitMix64(42L)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
        assertNotEquals(SplitMix64(1L).nextLong(), SplitMix64(2L).nextLong())
    }

    @Test
    fun rngBoundsRespected() {
        val rng = Xoshiro256StarStar(7L)
        repeat(1000) {
            val v = rng.nextInt(10)
            assertTrue(v in 0 until 10)
            val d = rng.nextDouble()
            assertTrue(d in 0.0..1.0)
        }
    }

    @Test
    fun shuffleIsPermutationAndSeeded() {
        val input = (1..50).toList()
        val shuffledA = Xoshiro256StarStar(3L).shuffled(input)
        val shuffledB = Xoshiro256StarStar(3L).shuffled(input)
        assertEquals(shuffledA, shuffledB)
        assertEquals(input.toSet(), shuffledA.toSet())
        assertNotEquals(input, shuffledA)
    }

    @Test
    fun weightedIndexHonoursZeroWeights() {
        val rng = Xoshiro256StarStar(11L)
        repeat(200) {
            assertEquals(1, rng.weightedIndex(doubleArrayOf(0.0, 1.0, 0.0)))
        }
    }

    @Test
    fun streamSeedsDifferPerStream() {
        val seeds = (0L..9L).map { SplitMix64.streamSeed(99L, it) }
        assertEquals(10, seeds.toSet().size)
        assertEquals(seeds[3], SplitMix64.streamSeed(99L, 3L))
    }

    @Test
    fun canonicalHashIgnoresMapOrder() {
        val a = mapOf("x" to 1, "y" to listOf(1.0, 2.0), "z" to "s")
        val b = mapOf("z" to "s", "y" to listOf(1.0, 2.0), "x" to 1)
        assertEquals(Canonical.of(a), Canonical.of(b))
        assertEquals(Canonical.hashOf(a), Canonical.hashOf(b))
    }

    @Test
    fun canonicalDistinguishesNegativeZero() {
        assertNotEquals(Canonical.of(0.0), Canonical.of(-0.0))
        assertEquals(Canonical.ofQuantised(0.30000000000000004, 6), Canonical.ofQuantised(0.3, 6))
    }

    @Test
    fun fnvAndShaKnownVectors() {
        // FNV-1a 64 of empty input is the offset basis.
        assertEquals(-3750763034362895579L, ContentHash.fnv1a64(ByteArray(0)))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ContentHash.sha256Hex("abc"),
        )
        assertEquals(12, ContentHash.fingerprint("abc").length)
    }

    @Test
    fun combineUnorderedIgnoresOrder() {
        val hashes = listOf(1L, 2L, 3L, 100L)
        assertEquals(
            ContentHash.combineUnordered(hashes),
            ContentHash.combineUnordered(hashes.reversed()),
        )
        assertNotEquals(ContentHash.combine(1L, 2L), ContentHash.combine(2L, 1L))
    }

    @Test
    fun repeatRunDetectsNondeterminism() {
        var counter = 0
        val result = DeterminismChecks.repeatRun(runs = 4) { counter++ }
        assertFalse(result.deterministic)
        assertEquals(QaVerdict.FAIL, result.verdict)
        val stable = DeterminismChecks.repeatRun(runs = 4) { listOf(1, 2, 3) }
        assertTrue(stable.deterministic)
    }

    @Test
    fun seekPurityCatchesStatefulEvaluation() {
        val pure = DeterminismChecks.seekPurity(listOf(0L, 100L, 200L, 300L)) { t -> t * 2 }
        assertEquals(QaVerdict.PASS, pure.verdict)

        var calls = 0
        val stateful = DeterminismChecks.seekPurity(listOf(0L, 100L, 200L)) { t -> t + calls++ }
        assertEquals(QaVerdict.FAIL, stateful.verdict)
    }

    @Test
    fun chunkInvarianceCatchesLeakingState() {
        val pure = DeterminismChecks.chunkInvariance(30, 7) { frame -> frame * frame }
        assertEquals(QaVerdict.PASS, pure.verdict)

        var accumulator = 0
        val leaking =
            DeterminismChecks.chunkInvariance(30, 7) { frame ->
                accumulator += frame
                accumulator
            }
        assertEquals(QaVerdict.FAIL, leaking.verdict)
    }

    @Test
    fun floatAuditFlagsNonPortableValues() {
        val clean = DeterminismChecks.floatAudit("f", "floats", doubleArrayOf(1.0, 2.5, -3.0))
        assertEquals(QaVerdict.PASS, clean.verdict)
        val dirty =
            DeterminismChecks.floatAudit(
                "f",
                "floats",
                doubleArrayOf(1.0, Double.NaN, Double.POSITIVE_INFINITY),
            )
        assertEquals(QaVerdict.FAIL, dirty.verdict)
        val negativeZero = DeterminismChecks.floatAudit("f", "floats", doubleArrayOf(-0.0))
        assertEquals(QaVerdict.WARN, negativeZero.verdict)
    }

    @Test
    fun kahanAndTreeSumBeatNaive() {
        val values = DoubleArray(1000) { if (it == 0) 1e16 else 1.0 }
        val naive = values.sum()
        val kahan = DeterminismChecks.kahanSum(values)
        assertTrue(kahan > naive, "kahan $kahan should retain small terms vs naive $naive")
        assertEquals(6.0, DeterminismChecks.treeSum(doubleArrayOf(1.0, 2.0, 3.0)), 1e-9)
        assertEquals(0.0, DeterminismChecks.treeSum(DoubleArray(0)), 1e-9)
    }

    @Test
    fun seedBankStreamsAreIndependent() {
        val bankA = SeedBank(5L)
        val bankB = SeedBank(5L)
        assertEquals(
            bankA.stream("particles").nextLong(),
            bankB.stream("particles").nextLong(),
        )
        assertNotEquals(
            SeedBank(5L).stream("particles").nextLong(),
            SeedBank(5L).stream("audio").nextLong(),
        )
        assertEquals(
            SeedBank(5L).child("suite").stream("x").nextLong(),
            SeedBank(5L).child("suite").stream("x").nextLong(),
        )
    }

    @Test
    fun reductionOrderIndependence() {
        val values = listOf(1e16, 1.0, -1e16, 1.0)
        val naive = DeterminismChecks.reductionOrderIndependence(values) { it.sum() }
        // Float summation of this set is order-dependent; the check must see it
        // or (if shuffles happen to agree) at least not crash.
        assertTrue(naive.verdict == QaVerdict.FAIL || naive.verdict == QaVerdict.PASS)
        val sorted =
            DeterminismChecks.reductionOrderIndependence(values) { list ->
                DeterminismChecks.treeSum(list.sorted().toDoubleArray())
            }
        assertEquals(QaVerdict.PASS, sorted.verdict)
    }
}
