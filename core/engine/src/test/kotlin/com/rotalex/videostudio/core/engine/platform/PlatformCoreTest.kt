package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class PlatformCoreTest {
    @Test
    fun clampAndLerp() {
        assertEquals(0.0, clamp01(-2.0))
        assertEquals(1.0, clamp01(2.0))
        assertEquals(5.0, lerp(0.0, 10.0, 0.5))
        assertEquals(10.0, lerp(0.0, 10.0, 2.0))
        assertEquals(0.5, inverseLerp(0.0, 10.0, 5.0))
        assertEquals(50.0, remap(5.0, 0.0, 10.0, 0.0, 100.0))
    }

    @Test
    fun easingEndpoints() {
        assertEquals(0.0, smoothStep(0.0))
        assertEquals(1.0, smoothStep(1.0))
        assertEquals(0.5, smoothStep(0.5), 1e-9)
        assertEquals(0.5, smootherStep(0.5), 1e-9)
        assertTrue(smootherStep(0.25) < smoothStep(0.25))
    }

    @Test
    fun seededRandomDeterministic() {
        val a = SeededRandom(42)
        val b = SeededRandom(42)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
        val c = SeededRandom(43)
        assertNotEquals(SeededRandom(42).nextLong(), c.nextLong())
    }

    @Test
    fun seededRandomRanges() {
        val random = SeededRandom(7)
        repeat(1000) {
            assertTrue(random.nextInt(6) in 0..5)
            val d = random.nextDouble()
            assertTrue(d >= 0.0 && d < 1.0)
            assertTrue(random.nextIntIn(3, 5) in 3..5)
        }
    }

    @Test
    fun seededShuffleIsPermutation() {
        val items = (1..20).toList()
        val shuffled = SeededRandom(9).shuffled(items)
        assertEquals(items.toSet(), shuffled.toSet())
        assertEquals(items, (1..20).toList())
        assertEquals(shuffled, SeededRandom(9).shuffled(items))
    }

    @Test
    fun weightedPickRespectsZeroWeights() {
        val random = SeededRandom(3)
        repeat(50) {
            assertEquals("b", random.pickWeighted(listOf("a", "b", "c"), listOf(0.0, 1.0, 0.0)))
        }
        assertThrows(PlatformException::class.java) {
            random.pickWeighted(listOf("a"), listOf(0.0))
        }
    }

    @Test
    fun stableHashAndBuckets() {
        assertEquals(stableHash64("hola"), stableHash64("hola"))
        assertNotEquals(stableHash64("hola"), stableHash64("hola!"))
        repeat(200) { i ->
            val bucket = bucketOf("install-$i", "update-1.0.0")
            assertTrue(bucket in 0 until 10000)
            assertEquals(bucket, bucketOf("install-$i", "update-1.0.0"))
        }
    }

    @Test
    fun hexRoundTrip() {
        val bytes = byteArrayOf(0, 1, 15, 16, 127, -128, -1)
        assertEquals("00010f107f80ff", bytes.toHex())
        assertArrayEquals(bytes, hexToBytes("00010F107F80FF"))
        assertThrows(PlatformException::class.java) { hexToBytes("abc") }
        assertThrows(PlatformException::class.java) { hexToBytes("zz") }
    }

    @Test
    fun base64UrlRoundTripAllLengths() {
        for (length in 0..64) {
            val bytes = SeededRandom(length.toLong()).nextBytes(length)
            val encoded = bytes.toBase64Url()
            assertFalse(encoded.contains('='))
            assertArrayEquals(bytes, base64UrlToBytes(encoded))
        }
    }

    @Test
    fun base64UrlRejectsForeignInput() {
        assertThrows(PlatformException::class.java) { base64UrlToBytes("ab=c") }
        assertThrows(PlatformException::class.java) { base64UrlToBytes("a b") }
        assertThrows(PlatformException::class.java) { base64UrlToBytes("a") }
        assertThrows(PlatformException::class.java) { base64UrlToBytes("ab+c") }
    }

    @Test
    fun constantTimeEqualsSemantics() {
        assertTrue(constantTimeEquals("abc", "abc"))
        assertFalse(constantTimeEquals("abc", "abd"))
        assertFalse(constantTimeEquals("abc", "abcd"))
        assertTrue(constantTimeEquals(ByteArray(0), ByteArray(0)))
    }

    @Test
    fun canonicalFieldsUnambiguous() {
        val left = canonicalFields("ab", "c")
        val right = canonicalFields("a", "bc")
        assertFalse(left.contentEquals(right))
        assertEquals(listOf("ab", "c"), decodeCanonicalFields(left, 2))
        assertThrows(PlatformException::class.java) { decodeCanonicalFields(left, 3) }
    }

    @Test
    fun canonicalMapOrderIndependent() {
        val a = canonicalMap(mapOf("b" to "2", "a" to "1"))
        val b = canonicalMap(mapOf("a" to "1", "b" to "2"))
        assertArrayEquals(a, b)
    }

    @Test
    fun timeWindowOperations() {
        val window = TimeWindow(100, 200)
        assertTrue(150 in window)
        assertFalse(200 in window)
        assertEquals(100, window.durationMs)
        assertEquals(TimeWindow(150, 200), window.intersection(TimeWindow(150, 300)))
        assertNull(window.intersection(TimeWindow(300, 400)))
        assertEquals(TimeWindow(100, 300), window.union(TimeWindow(200, 300)))
        assertNull(window.union(TimeWindow(400, 500)))
    }

    @Test
    fun mergeWindowsAndCoverage() {
        val windows = listOf(TimeWindow(0, 10), TimeWindow(5, 15), TimeWindow(30, 40), TimeWindow(15, 20))
        assertEquals(listOf(TimeWindow(0, 20), TimeWindow(30, 40)), mergeWindows(windows))
        assertEquals(30, coveredMs(windows))
        assertEquals(emptyList<TimeWindow>(), mergeWindows(emptyList()))
    }

    @Test
    fun platformIds() {
        assertTrue(PlatformIds.isValid("project-1"))
        assertFalse(PlatformIds.isValid("Project 1"))
        assertFalse(PlatformIds.isValid("-x"))
        assertEquals("hola-mundo", PlatformIds.slugify("¡Hola, Mundo!"))
        assertEquals(PlatformIds.derived("project", "seed"), PlatformIds.derived("project", "seed"))
        assertTrue(PlatformIds.isValid(PlatformIds.derived("project", "seed")))
    }

    @Test
    fun byteFormattingAndParsing() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1 KiB", formatBytes(1024))
        assertEquals("1.5 MiB", formatBytes(1536 * 1024))
        assertEquals(1024L, parseBytes("1KiB"))
        assertEquals(1500L, parseBytes("1.5KB"))
        assertEquals(2L * 1024 * 1024, parseBytes("2 MiB"))
        assertThrows(PlatformException::class.java) { parseBytes("lots") }
    }

    @Test
    fun durationFormatting() {
        assertEquals("250ms", formatDurationMs(250))
        assertEquals("45s", formatDurationMs(45_000))
        assertEquals("2m 05s", formatDurationMs(125_000))
        assertEquals("1h 02m 03s", formatDurationMs(3_723_000))
    }

}
