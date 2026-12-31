package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.AlphaMode
import com.rotalex.videostudio.core.engine.engine2.cas.Canvas
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyComponents
import com.rotalex.videostudio.core.engine.engine2.cas.CasKeyV2
import com.rotalex.videostudio.core.engine.engine2.cas.ChunkKind
import com.rotalex.videostudio.core.engine.engine2.cas.ColorSpace
import com.rotalex.videostudio.core.engine.engine2.cas.Density
import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import com.rotalex.videostudio.core.engine.engine2.cas.GarbageCollector
import com.rotalex.videostudio.core.engine.engine2.cas.GcPolicy
import com.rotalex.videostudio.core.engine.engine2.cas.InMemoryCasStore
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.clock.Easings
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalReader
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalWriter
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import com.rotalex.videostudio.core.engine.engine2.core.SeededRng
import com.rotalex.videostudio.core.engine.engine2.scheduler.CanonicalSplitter
import com.rotalex.videostudio.core.engine.engine2.scheduler.FrameCostModel
import com.rotalex.videostudio.core.engine.engine2.scheduler.SplitPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Property-style tests with seeded generation: invariants that must hold
 * for every input, not just the examples above. Seeds are fixed so
 * failures reproduce exactly.
 */
class PropertyTest {
    @Test
    fun splitAlwaysValidForRandomRangesAndPolicies() {
        val rng = SeededRng(1234)
        val policies = listOf(SplitPolicy.DEFAULT, SplitPolicy.FINE, SplitPolicy.COARSE)
        repeat(200) {
            val start = rng.nextInt(0, 500).toLong()
            val length = rng.nextInt(1, 5000).toLong()
            val policy = policies[rng.nextInt(policies.size)]
            val cost = FrameCostModel { frame -> 1.0 + ((frame * 7919) % 5) }
            val plan = CanonicalSplitter.split(FrameRange(start, start + length), policy, cost)
            assertEquals(emptyList<String>(), plan.validate(), "range [$start,${start + length}) policy=$policy")
            assertEquals(length, plan.chunks.sumOf { it.frames })
            assertTrue(plan.chunks.size <= policy.maxChunks)
        }
    }

    @Test
    fun casKeyRoundTripForRandomComponents() {
        val rng = SeededRng(99)
        val densities = listOf(Density.of(1, 3), Density.of(1, 2), Density.X1, Density.of(3, 2), Density.X2)
        repeat(100) {
            val start = rng.nextInt(0, 10000).toLong()
            val components =
                CasKeyComponents(
                    account = AccountId("cuenta-" + rng.nextInt(5)),
                    project = ProjectId("proyecto-" + rng.nextInt(5)),
                    kind = ChunkKind.entries[rng.nextInt(ChunkKind.entries.size)],
                    density = densities[rng.nextInt(densities.size)],
                    canvas = Canvas(1080, 1920),
                    frameStart = start,
                    frameEndExclusive = start + rng.nextInt(1, 600),
                    frameRate = FrameRate.FPS_30,
                    colorSpace = ColorSpace.entries[rng.nextInt(ColorSpace.entries.size)],
                    alpha = AlphaMode.entries[rng.nextInt(AlphaMode.entries.size)],
                    presetId = "preset-" + rng.nextInt(10),
                    presetVersion = rng.nextInt(1, 5),
                    paramsDigest = Hashing.sha256Hex("params-" + rng.nextInt(100)),
                    assetsDigest = Hashing.sha256Hex("assets-" + rng.nextInt(100)),
                    engineVersion = "2.0." + rng.nextInt(5),
                    encoderProfile = "h264-reel-v1",
                )
            val key = CasKeyV2(components)
            val parsed = CasKeyV2.parse(key.toTransportString())
            assertTrue(parsed.isOk)
            assertEquals(components, parsed.valueOrNull()?.components)
            assertEquals(key.digest, parsed.valueOrNull()?.digest)
        }
    }

    @Test
    fun canonicalEncodingInjectiveForRandomFields() {
        val rng = SeededRng(7)
        val seen = mutableMapOf<String, Pair<String, String>>()
        repeat(1000) {
            val a = (0 until rng.nextInt(1, 8)).map { 'a' + rng.nextInt(3) }.joinToString("")
            val b = (0 until rng.nextInt(1, 8)).map { 'a' + rng.nextInt(3) }.joinToString("")
            val encoded = CanonicalWriter().field("x", a).field("y", b).build()
            val previous = seen.put(encoded, a to b)
            if (previous != null) {
                assertEquals(previous, a to b, "canonical collision")
            }
            val parsed = CanonicalReader.parse(encoded)!!
            assertEquals(a, parsed.fields["x"])
            assertEquals(b, parsed.fields["y"])
        }
    }

    @Test
    fun rationalArithmeticIdentities() {
        val rng = SeededRng(31)
        repeat(500) {
            val a = Rational(rng.nextInt(-100, 100).toLong(), rng.nextInt(1, 50).toLong())
            val b = Rational(rng.nextInt(-100, 100).toLong(), rng.nextInt(1, 50).toLong())
            assertEquals((a + b).normalized(), (b + a).normalized())
            assertEquals((a * b).normalized(), (b * a).normalized())
            assertEquals(a.normalized(), (a + Rational.ZERO).normalized())
            assertEquals(Rational.ZERO, (a - a).normalized())
            if (b.numerator != 0L) {
                assertEquals(a.normalized(), ((a / b) * b).normalized())
            }
        }
    }

    @Test
    fun gcNeverRemovesPinnedForRandomStores() {
        val rng = SeededRng(2024)
        repeat(50) { trial ->
            val store = InMemoryCasStore()
            val pinnedDigests = mutableSetOf<String>()
            val count = rng.nextInt(1, 30)
            for (i in 0 until count) {
                val key =
                    CasKeyV2(
                        CasKeyComponents(
                            AccountId("cuenta-" + rng.nextInt(3)),
                            ProjectId("p1"),
                            ChunkKind.FRAMES,
                            Density.X1,
                            Canvas.VERTICAL_1080,
                            i * 60L,
                            i * 60L + 60,
                            FrameRate.FPS_30,
                            ColorSpace.SRGB,
                            AlphaMode.OPAQUE,
                            "preset-x",
                            1,
                            Hashing.sha256Hex("params-$trial"),
                            Hashing.sha256Hex("assets"),
                            "2.0.0",
                            "h264-reel-v1",
                        ),
                    )
                store.put(key, ByteArray(rng.nextInt(1, 500)), LogicalTime(rng.nextInt(0, 1000).toLong()))
                if (rng.nextBoolean(0.3)) {
                    store.pin(key)
                    pinnedDigests += key.digest
                }
            }
            val gc =
                GarbageCollector(
                    GcPolicy(graceMillis = 0, byteBudget = rng.nextInt(0, 2000).toLong()),
                )
            gc.run(store, emptyList(), LogicalTime(1_000_000), dryRun = false)
            val remaining = store.list().map { it.key.digest }.toSet()
            assertTrue(
                remaining.containsAll(pinnedDigests),
                "trial $trial: pinned entry collected",
            )
        }
    }

    @Test
    fun easingOutputsBoundedForRandomT() {
        val rng = SeededRng(5)
        for (name in Easings.names()) {
            val easing = Easings.byName(name)!!
            repeat(200) {
                val value = easing.apply(rng.nextDouble())
                // Back/elastic overshoot is intentional but bounded.
                assertTrue(value in -0.5..1.5, "$name produced $value")
            }
        }
    }

    @Test
    fun frameRangeCoalesceIdempotent() {
        val rng = SeededRng(77)
        repeat(200) {
            val ranges =
                (0 until rng.nextInt(1, 20)).map {
                    val start = rng.nextInt(0, 1000).toLong()
                    FrameRange(start, start + rng.nextInt(0, 200))
                }
            val once = FrameRange.coalesce(ranges)
            val twice = FrameRange.coalesce(once)
            assertEquals(once, twice)
            // Coalesced ranges are disjoint and sorted.
            for (i in 1 until once.size) {
                assertTrue(once[i].start > once[i - 1].endExclusive)
            }
        }
    }

    @Test
    fun rngDistributionSanity() {
        val rng = SeededRng(4242)
        val samples = List(10_000) { rng.nextDouble() }
        val mean = samples.average()
        assertTrue(mean in 0.48..0.52, "mean=$mean")
        assertTrue(samples.all { it in 0.0..1.0 })
        assertFalse(samples.distinct().size < 9_000)
    }
}
