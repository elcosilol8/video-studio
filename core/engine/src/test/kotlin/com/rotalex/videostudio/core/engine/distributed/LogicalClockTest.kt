package com.rotalex.videostudio.core.engine.distributed
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LogicalClockTest {
    @Test fun lamportTickAndObserve() {
        val clock = LamportClock("a")
        assertEquals(1L, clock.tick().counter)
        assertEquals(2L, clock.tick().counter)
        val merged = clock.observe(LamportTimestamp(10L, "b"))
        assertEquals(11L, merged.counter)
        assertEquals(12L, clock.tick().counter)
    }

    @Test fun lamportOrderingAndParse() {
        assertTrue(LamportTimestamp(1L, "a") < LamportTimestamp(1L, "b"))
        assertTrue(LamportTimestamp(1L, "b") < LamportTimestamp(2L, "a"))
        assertEquals(LamportTimestamp(42L, "worker-1"), LamportTimestamp.parse("42@worker-1"))
        assertNull(LamportTimestamp.parse("nope"))
        assertNull(LamportTimestamp.parse("-1@a"))
    }

    @Test fun vectorClockCausality() {
        val a = VectorClock.EMPTY.tick("a").tick("a")
        val b = a.tick("b")
        assertEquals(CausalRelation.BEFORE, a.relationTo(b))
        assertEquals(CausalRelation.AFTER, b.relationTo(a))
        assertEquals(CausalRelation.EQUAL, a.relationTo(a))
        val concurrent = VectorClock.EMPTY.tick("c")
        assertEquals(CausalRelation.CONCURRENT, a.relationTo(concurrent))
        assertTrue(a.happensBeforeOrEqual(b))
    }

    @Test fun vectorClockMergeAndCodec() {
        val a = VectorClock(mapOf("a" to 3L, "b" to 1L))
        val b = VectorClock(mapOf("a" to 1L, "b" to 5L, "c" to 2L))
        val merged = a.merge(b)
        assertEquals(3L, merged.counterOf("a"))
        assertEquals(5L, merged.counterOf("b"))
        assertEquals(merged, VectorClock.parse(merged.text))
        assertEquals(VectorClock.EMPTY, VectorClock.parse(""))
        assertNull(VectorClock.parse("bad"))
    }

    @Test fun hlcMonotonicUnderWallRegression() {
        var wall = 1000L
        val clock = HybridLogicalClock("n1", { wall })
        val first = clock.now()
        wall = 500L
        val second = clock.now()
        assertTrue(second > first)
        assertEquals(1000L, second.physicalMillis)
        wall = 2000L
        val third = clock.now()
        assertEquals(2000L, third.physicalMillis)
        assertEquals(0, third.logical)
    }

    @Test fun hlcObserveAndDriftRejection() {
        var wall = 1000L
        val clock = HybridLogicalClock("n1", { wall }, maxDriftMillis = 5000L)
        val merged = clock.observe(HlcTimestamp(1500L, 3, "n2"))
        assertNotNull(merged)
        assertTrue(merged!!.physicalMillis >= 1500L)
        assertNull(clock.observe(HlcTimestamp(100000L, 0, "n2")))
    }
}
