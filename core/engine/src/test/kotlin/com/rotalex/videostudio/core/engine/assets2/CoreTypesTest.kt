package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.abs

class CoreTypesTest {

    @Test
    fun `asset id validation`() {
        assertTrue(AssetId.isValid("asset-1"))
        assertTrue(AssetId.isValid("A.b_c-2"))
        assertFalse(AssetId.isValid(""))
        assertFalse(AssetId.isValid("-leading-dash"))
        assertFalse(AssetId.isValid("has space"))
        assertFalse(AssetId.isValid("slash/name"))
        assertTrue(AssetId.parse("ok-1").isOk)
        assertTrue(AssetId.parse("nope!").isErr)
        assertThrows<IllegalArgumentException> { AssetId("bad id") }
    }

    @Test
    fun `derived asset id is deterministic`() {
        val hash = Hashing.sha256OfText("hello")
        assertEquals(AssetId.derived(hash, 3), AssetId.derived(hash, 3))
        assertNotEquals(AssetId.derived(hash, 3), AssetId.derived(hash, 4))
        assertTrue(AssetId.derived(hash, 0).value.startsWith("a-"))
    }

    @Test
    fun `content hash parse and shard`() {
        val hash = Hashing.sha256OfText("hello")
        assertEquals(64, hash.hex.length)
        assertEquals(hash, ContentHash.parse(hash.hex).getOrNull())
        assertEquals(hash, ContentHash.parse("sha256:" + hash.hex.uppercase()).getOrNull())
        assertTrue(ContentHash.parse("xyz").isErr)
        assertEquals(12, hash.short().length)
        val shard = hash.shardPath()
        assertTrue(shard.startsWith(hash.hex.substring(0, 2) + "/"))
        assertTrue(shard.endsWith(hash.hex))
        assertEquals(hash, ContentHash.fromBytes(hash.toBytes()))
    }

    @Test
    fun `hex round trip`() {
        val bytes = byteArrayOf(0, 1, 15, 16, 127, -128, -1)
        assertEquals("00010f107f80ff", bytes.toHex())
        assertTrue(bytes.contentEquals(hexToBytes("00010f107f80ff")!!))
        assertNull(hexToBytes("abc"))
        assertNull(hexToBytes("zz"))
        assertEquals(0, hexToBytes("")!!.size)
    }

    @Test
    fun `mime parse and match`() {
        val mime = MimeType.parse("Video/MP4; codecs=avc1")!!
        assertEquals("video/mp4", mime.toString())
        assertTrue(mime.matches("video/*"))
        assertTrue(mime.matches("video/mp4"))
        assertTrue(mime.matches("*/*"))
        assertFalse(mime.matches("audio/*"))
        assertNull(MimeType.parse("not-a-mime"))
        assertNull(MimeType.parse("/mp4"))
        assertNull(MimeType.parse("video/"))
        assertNull(MimeType.parse("video/mp4/extra"))
    }

    @Test
    fun `media kind from mime and extension`() {
        assertEquals(MediaKind.VIDEO, MediaKind.fromMime(MimeType.parse("video/webm")!!))
        assertEquals(MediaKind.VECTOR, MediaKind.fromMime(MimeType.parse("image/svg+xml")!!))
        assertEquals(MediaKind.IMAGE, MediaKind.fromMime(MimeType.parse("image/png")!!))
        assertEquals(MediaKind.FONT, MediaKind.fromMime(MimeType.parse("font/woff2")!!))
        assertEquals(MediaKind.SUBTITLE, MediaKind.fromMime(MimeType.parse("text/vtt")!!))
        assertEquals(MediaKind.AUDIO, MediaKind.fromExtension("mp3"))
        assertEquals(MediaKind.VIDEO, MediaKind.fromExtension(".MOV"))
        assertNull(MediaKind.fromExtension("unknownext"))
        assertTrue(MediaKind.VIDEO.isTimed)
        assertTrue(MediaKind.IMAGE.isVisual)
        assertFalse(MediaKind.AUDIO.isVisual)
    }

    @Test
    fun `mime registry lookups`() {
        assertEquals("video/mp4", MimeRegistry.byExtension("mp4").toString())
        assertEquals("video/mp4", MimeRegistry.byExtension(".M4V").toString())
        assertNull(MimeRegistry.byExtension("nope"))
        assertEquals("jpg", MimeRegistry.extensionFor(MimeType.parse("image/jpeg")!!))
        assertTrue(MimeRegistry.extensionsFor(MimeType.parse("video/mp4")!!).contains("m4v"))
        assertEquals("mp4", MimeRegistry.extensionOf("a/b/clip.MP4"))
        assertEquals("", MimeRegistry.extensionOf("noext"))
        assertEquals("", MimeRegistry.extensionOf(".hidden"))
        assertEquals("clip", MimeRegistry.stemOf("clip.mp4"))
        assertEquals("archive.tar", MimeRegistry.stemOf("archive.tar.gz"))
        assertTrue(MimeRegistry.isKnownExtension("webp"))
        assertFalse(MimeRegistry.isKnownExtension("exe"))
    }

    @Test
    fun `result type combinators`() {
        val ok = AssetResult.ok(2)
        assertEquals(4, ok.map { it * 2 }.getOrNull())
        assertEquals(3, ok.flatMap { AssetResult.ok(it + 1) }.getOrNull())
        val err: AssetResult<Int> =
            AssetResult.err(AssetErrorCode.NOT_FOUND, "missing")
        assertTrue(err.map { 1 }.isErr)
        assertEquals(-1, err.getOrElse { -1 })
        assertEquals(AssetErrorCode.NOT_FOUND, err.errorOrNull()?.code)
        val all = listOf(AssetResult.ok(1), AssetResult.ok(2)).allOrFirstError()
        assertEquals(listOf(1, 2), all.getOrNull())
        val mixed = listOf(AssetResult.ok(1), err).allOrFirstError()
        assertTrue(mixed.isErr)
    }

    @Test
    fun `validation report aggregation`() {
        val collector = IssueCollector()
        collector.warning("w", "f", "warn")
        collector.error("e", "f", "err")
        collector.check(false, "c", "f", "check failed")
        collector.check(true, "c2", "f", "ok")
        val report = collector.build()
        assertTrue(report.hasErrors)
        assertFalse(report.hasBlockers)
        assertEquals(1, report.warnings.size)
        assertEquals(2, report.errors.size)
        assertEquals(listOf("w", "e", "c"), report.codes())
        assertTrue(ValidationReport.CLEAN.isClean)
        assertEquals(4, report.plus(report).issues.size - 2)
    }

    @Test
    fun `dimensions aspect and scaling`() {
        val fhd = Dimensions.FHD
        assertEquals(16 to 9, fhd.aspectFraction())
        assertEquals("16:9", fhd.aspectLabel())
        assertEquals("16:9", fhd.commonAspectLabel())
        assertEquals("9:16", Dimensions.VERTICAL_FHD.commonAspectLabel())
        assertEquals("1:1", Dimensions(500, 500).commonAspectLabel())
        assertTrue(fhd.isLandscape)
        assertTrue(Dimensions.VERTICAL_FHD.isPortrait)
        assertEquals(2_073_600L, fhd.pixels)
        assertTrue(abs(fhd.megapixels - 2.0736) < 0.001)
        assertEquals(Dimensions(1280, 720), fhd.fitWithin(1280, 720))
        assertEquals(fhd, fhd.fitWithin(3840, 2160))
        assertEquals(Dimensions(3840, 2160), fhd.fitWithin(3840, 2160, allowUpscale = true))
        assertEquals(Dimensions(1280, 720), fhd.scaleToLongEdge(1280))
        assertEquals(fhd, fhd.scaleToLongEdge(4000))
        assertEquals(Dimensions(1920, 1080), Dimensions(1921, 1081).evenAligned())
        assertEquals(Dimensions(1080, 1920), fhd.rotated(90))
        assertEquals(fhd, fhd.rotated(180))
        assertEquals(fhd, fhd.rotated(-360))
        assertEquals(Dimensions(1920, 1080), Dimensions.parse("1920x1080"))
        assertEquals(Dimensions(1920, 1080), Dimensions.parse("1920 × 1080"))
        assertNull(Dimensions.parse("1920"))
        assertNull(Dimensions.parse("0x10"))
        assertThrows<IllegalArgumentException> { Dimensions(0, 10) }
    }

    @Test
    fun `rational arithmetic and fps labels`() {
        assertEquals(Rational.of(1, 2), Rational.of(2, 4))
        assertEquals(Rational.of(3, 4), Rational.of(1, 2) + Rational.of(1, 4))
        assertEquals(Rational.of(1, 6), Rational.of(1, 2) * Rational.of(1, 3))
        assertEquals(Rational.of(3, 2), Rational.of(1, 2) / Rational.of(1, 3))
        assertEquals(Rational.FPS_2997, Rational.parse("30000/1001"))
        assertEquals(Rational.FPS_30, Rational.parse("30"))
        assertNull(Rational.parse("1/0"))
        assertNull(Rational.parse("abc"))
        assertEquals("29.97", Rational.FPS_2997.fpsLabel())
        assertEquals("30", Rational.FPS_30.fpsLabel())
        assertEquals("23.98", Rational.FPS_23976.fpsLabel())
        assertTrue(abs(Rational.FPS_30.frameDurationMs() - 33.333) < 0.01)
        val approx = Rational.fromDouble(29.97)
        assertTrue(abs(approx.value - 29.97) < 0.001)
        assertEquals(Rational.of(0, 1), Rational.fromDouble(0.0))
        assertTrue(Rational.of(4, 2).reduced().isInteger)
    }

    @Test
    fun `byte size formatting and parsing`() {
        assertEquals("512 B", ByteSize(512).human())
        assertEquals("1.0 KiB", ByteSize(1024).human())
        assertEquals("1.5 MiB", ByteSize(1536 * 1024).human())
        assertEquals("1.0 GiB", ByteSize(1024L * 1024 * 1024).human())
        assertEquals("1.5 GB", ByteSize(1_500_000_000).humanDecimal())
        assertEquals(10_000_000L, ByteSize.parse("10MB")!!.bytes)
        assertEquals(10_485_760L, ByteSize.parse("10 MiB")!!.bytes)
        assertEquals(2048L, ByteSize.parse("2048")!!.bytes)
        assertEquals(1_500_000_000L, ByteSize.parse("1.5gb")!!.bytes)
        assertNull(ByteSize.parse("10XB"))
        assertNull(ByteSize.parse("abc"))
        assertEquals(ByteSize(300), ByteSize(100) + ByteSize(200))
        assertEquals(ByteSize(0), ByteSize(100) - ByteSize(200))
        assertTrue(ByteSize(200) > ByteSize(100))
        assertEquals(1024L * 1024, ByteSize.mib(1.0).bytes)
    }

    @Test
    fun `time range operations`() {
        val range = TimeRangeMs(1000, 5000)
        assertEquals(4000, range.durationMs)
        assertTrue(range.contains(1000))
        assertFalse(range.contains(5000))
        assertTrue(range.overlaps(TimeRangeMs(4000, 6000)))
        assertFalse(range.overlaps(TimeRangeMs(5000, 6000)))
        assertEquals(TimeRangeMs(4000, 5000), range.intersection(TimeRangeMs(4000, 6000)))
        assertNull(range.intersection(TimeRangeMs(6000, 7000)))
        assertEquals(TimeRangeMs(1000, 6000), range.union(TimeRangeMs(4000, 6000)))
        assertEquals(TimeRangeMs(0, 4000), range.shifted(-2000))
        assertEquals(TimeRangeMs(1000, 3000), range.clampedTo(3000))
        assertEquals(TimeRangeMs(100, 600), TimeRangeMs.ofDuration(100, 500))
        assertThrows<IllegalArgumentException> { TimeRangeMs(500, 100) }
    }

    @Test
    fun `duration format and parse`() {
        assertEquals("01:05.500", formatDurationMs(65_500))
        assertEquals("01:01:05.500", formatDurationMs(3_665_500))
        assertEquals("00:00:05.000", formatDurationMs(5000, alwaysHours = true))
        assertEquals(65_500L, parseDurationMs("01:05.5"))
        assertEquals(3_665_500L, parseDurationMs("1:01:05.5"))
        assertEquals(90_000L, parseDurationMs("90"))
        assertNull(parseDurationMs("1:99"))
        assertNull(parseDurationMs("abc"))
        assertNull(parseDurationMs(""))
        assertNull(parseDurationMs("1:2:3:4"))
    }

    @Test
    fun `slugify and tag normalization`() {
        assertEquals("hola-mundo", slugify("¡Hola, Mundo!"))
        assertEquals("video-final-2026", slugify("Video Final (2026)"))
        assertEquals("asset", slugify("***"))
        assertTrue(slugify("a".repeat(200)).length <= 64)
        assertEquals("nino", foldAccents("Niño"))
        assertEquals("camara-lenta", normalizeTag(" Cámara Lenta "))
        assertEquals("b-roll", normalizeTag("B_roll"))
        assertNull(normalizeTag("   "))
        assertNull(normalizeTag("x".repeat(60)))
        assertEquals(
            setOf("drone", "playa"),
            normalizeTags(listOf("Drone", "playa", "DRONE", ""))
        )
    }

    @Test
    fun `seeded random is deterministic`() {
        val a = SeededRandom(42)
        val b = SeededRandom(42)
        repeat(20) { assertEquals(a.nextLong(), b.nextLong()) }
        val c = SeededRandom(7)
        repeat(100) {
            val value = c.nextInt(10)
            assertTrue(value in 0..9)
        }
        val shuffled1 = SeededRandom(1).shuffled((1..20).toList())
        val shuffled2 = SeededRandom(1).shuffled((1..20).toList())
        assertEquals(shuffled1, shuffled2)
        assertEquals((1..20).toSet(), shuffled1.toSet())
        assertEquals(5, SeededRandom(1).sample((1..20).toList(), 5).size)
        val doubles = SeededRandom(3)
        repeat(50) {
            val d = doubles.nextDouble()
            assertTrue(d >= 0.0 && d < 1.0)
        }
    }

    @Test
    fun `ewma percentile entropy escaping`() {
        val ewma = Ewma(0.5)
        assertEquals(10.0, ewma.add(10.0), 0.001)
        assertEquals(15.0, ewma.add(20.0), 0.001)
        assertEquals(2, ewma.samples)
        ewma.reset()
        assertNull(ewma.value)

        val values = (1..100).map { it.toDouble() }
        assertEquals(50.0, percentile(values, 50.0)!!, 0.001)
        assertEquals(95.0, percentile(values, 95.0)!!, 0.001)
        assertEquals(1.0, percentile(values, 0.0)!!, 0.001)
        assertNull(percentile(emptyList(), 50.0))

        val uniform = LongArray(256) { 10 }
        assertTrue(abs(shannonEntropy(uniform) - 8.0) < 0.01)
        assertEquals(0.0, shannonEntropy(LongArray(256)), 0.001)

        assertEquals("&lt;b&gt;&amp;&quot;x&quot;", escapeHtml("<b>&\"x\""))
        assertEquals("a\\[b\\]", escapeMarkdown("a[b]"))
        assertEquals(2L, daysBetween(0, 2 * DAY_MS + 1000))
        assertEquals(-1L, daysBetween(DAY_MS, 0))
    }
}
