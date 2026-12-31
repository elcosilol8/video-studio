package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HardeningTest {
    @Test
    fun relativePathSafety() {
        assertTrue(checkRelativePath("a/b/c.txt").safe)
        assertEquals("a/b.txt", checkRelativePath("a/./b.txt").normalized)
        assertEquals(PathRejection.TRAVERSAL, checkRelativePath("../escape").rejection)
        assertEquals(PathRejection.TRAVERSAL, checkRelativePath("a/../../escape").rejection)
        assertEquals(PathRejection.ABSOLUTE, checkRelativePath("/etc/passwd").rejection)
        assertEquals(PathRejection.ABSOLUTE, checkRelativePath("C:/windows").rejection)
        assertEquals(PathRejection.BACKSLASH, checkRelativePath("a\\b").rejection)
        assertEquals(PathRejection.RESERVED_NAME, checkRelativePath("con.txt").rejection)
        assertTrue(isPathInside("exports", "exports/project/a.json"))
        assertFalse(isPathInside("exports", "exports2/a.json"))
    }

    @Test
    fun extractionPlanGuards() {
        val limits = ExtractionLimits(100, 10_000_000, 5_000_000, 50.0, setOf("json", "png"))
        val good =
            planExtraction(
                listOf(ArchiveEntryInfo("a.json", 100, 500, false), ArchiveEntryInfo("img/b.png", 1000, 1200, false)),
                limits,
            )
        assertTrue(good.ok)
        val bomb = planExtraction(listOf(ArchiveEntryInfo("a.json", 100, 1_000_000, false)), limits)
        assertFalse(bomb.ok)
        val slip = planExtraction(listOf(ArchiveEntryInfo("../evil.json", 10, 10, false)), limits)
        assertFalse(slip.ok)
        val symlink = planExtraction(listOf(ArchiveEntryInfo("a.json", 10, 10, true)), limits)
        assertFalse(symlink.ok)
        val exe = planExtraction(listOf(ArchiveEntryInfo("a.exe", 10, 10, false)), limits)
        assertFalse(exe.ok)
    }

    @Test
    fun passwordPolicy() {
        val weak = assessPassword("password123")
        assertFalse(weak.acceptable)
        val strong = assessPassword("una frase larga y unica 42!")
        assertTrue(strong.acceptable)
        assertTrue(strong.score > weak.score)
        val personal = assessPassword("jessica-es-genial-2026", userInfo = listOf("jessica"))
        assertFalse(personal.acceptable)
        val short = assessPassword("Ab1!")
        assertFalse(short.acceptable)
    }

    @Test
    fun rateLimiterTokenBucket() {
        val limiter = RateLimiter(capacity = 3, refillPerSecond = 1.0)
        val t0 = 1_000_000L
        assertTrue(limiter.tryAcquire("ip", t0))
        assertTrue(limiter.tryAcquire("ip", t0))
        assertTrue(limiter.tryAcquire("ip", t0))
        assertFalse(limiter.tryAcquire("ip", t0))
        assertTrue(limiter.retryAfterMs("ip", t0) in 1..1000)
        assertTrue(limiter.tryAcquire("ip", t0 + 1000))
        assertTrue(limiter.tryAcquire("other", t0))
    }

    @Test
    fun loginThrottleBackoff() {
        val throttle = LoginThrottle(freeAttempts = 3, baseDelayMs = 1000, maxDelayMs = 60_000)
        assertEquals(0, throttle.delayForFailures(3))
        assertEquals(1000, throttle.delayForFailures(4))
        assertEquals(2000, throttle.delayForFailures(5))
        assertEquals(60_000, throttle.delayForFailures(100))
        val t0 = 5_000_000L
        repeat(4) { throttle.recordFailure("user", t0) }
        assertEquals(1000, throttle.waitMs("user", t0))
        assertEquals(0, throttle.waitMs("user", t0 + 1000))
        throttle.recordSuccess("user")
        assertEquals(0, throttle.failures("user"))
    }

    @Test
    fun redactionAndMasking() {
        val redacted = redactSecrets("password=hunter2 token: abc123 Bearer xyz.123")
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("abc123"))
        assertTrue(redacted.contains("[redacted]"))
        assertEquals("****1234", maskIdentifier("abcd1234"))
        assertEquals("**", maskIdentifier("ab"))
    }

    @Test
    fun contentSniffing() {
        val png = hexToBytes("89504e470d0a1a0a") + ByteArray(16)
        assertEquals("png", sniffContentType(png)?.id)
        assertFalse(extensionMismatch("foto.png", png))
        assertTrue(extensionMismatch("foto.jpg", png))
        val json = """{"a":1}""".encodeToByteArray()
        assertEquals("json", sniffContentType(json)?.id)
        val mp4 = ByteArray(4) + "ftyp".encodeToByteArray() + ByteArray(8)
        assertEquals("mp4", sniffContentType(mp4)?.id)
        assertNull(sniffContentType(byteArrayOf(0, 1, 2, 3, -1, -2)))
    }
}
