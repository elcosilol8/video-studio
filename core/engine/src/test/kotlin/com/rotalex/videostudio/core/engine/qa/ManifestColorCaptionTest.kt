package com.rotalex.videostudio.core.engine.qa

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ManifestColorCaptionTest {
    private fun entry(
        id: String,
        sha: String = "a".repeat(64),
    ): GoldenEntry =
        GoldenEntry(
            id = id,
            file = "goldens/$id.png",
            width = 1080,
            height = 1920,
            sha256 = sha,
            perceptualHash = 0x1234L,
            engineVersion = "1.0",
            presetId = "preset-$id",
            tags = setOf("cover"),
        )

    @Test
    fun manifestLifecycleAndAudit() {
        val manifest = GoldenManifest("reels")
        manifest.propose(entry("day01"), actor = "ci", atEpochMs = 1000)
        assertEquals(GoldenState.PROPOSED, manifest.entry("day01")!!.state)
        manifest.approve("day01", actor = "jessica", atEpochMs = 2000)
        val approved = manifest.entry("day01")!!
        assertEquals(GoldenState.APPROVED, approved.state)
        assertEquals("jessica", approved.approvedBy)
        assertEquals(2, manifest.auditTrail().size)
        assertThrows(IllegalArgumentException::class.java) {
            manifest.approve("day01", "jessica", 3000)
        }
    }

    @Test
    fun manifestSerialisationRoundTrips() {
        val manifest = GoldenManifest("reels")
        manifest.propose(entry("day01"), "ci", 1000)
        manifest.approve("day01", "jessica", 2000, note = "looks good")
        manifest.propose(entry("day02", "b".repeat(64)), "ci", 1500)
        val text = manifest.serialize()
        val parsed = GoldenManifest.parse(text)
        assertEquals("reels", parsed.suiteName)
        assertEquals(2, parsed.size)
        assertEquals(GoldenState.APPROVED, parsed.entry("day01")!!.state)
        assertEquals(setOf("cover"), parsed.entry("day01")!!.tags)
        assertEquals(manifest.auditTrail().size, parsed.auditTrail().size)
        assertEquals(text, parsed.serialize())
    }

    @Test
    fun promotionGuardBlocksBigVisualJump() {
        val manifest = GoldenManifest("reels")
        manifest.propose(entry("day01"), "ci", 1000)
        manifest.approve("day01", "jessica", 2000)
        assertThrows(IllegalArgumentException::class.java) {
            manifest.promote(
                "day01",
                "c".repeat(64),
                newPerceptualHash = -1L,
                actor = "ci",
                atEpochMs = 3000,
            )
        }
        val promoted =
            manifest.promote(
                "day01",
                "c".repeat(64),
                newPerceptualHash = -1L,
                actor = "jessica",
                atEpochMs = 3000,
                force = true,
            )
        assertEquals("c".repeat(64), promoted.sha256)
    }

    @Test
    fun stalenessAndDuplicates() {
        val manifest = GoldenManifest("reels")
        manifest.propose(entry("a"), "ci", 1)
        manifest.approve("a", "jessica", 2)
        manifest.propose(entry("b"), "ci", 1)
        assertTrue(manifest.entry("a")!!.isStaleFor("2.0"))
        assertEquals(1, manifest.duplicateContent().size)
        assertEquals(2, manifest.attentionList("2.0").size)
    }

    @Test
    fun manifestDiff() {
        val before = GoldenManifest("s")
        before.propose(entry("a"), "ci", 1)
        before.propose(entry("b", "b".repeat(64)), "ci", 1)
        val after = GoldenManifest("s")
        after.propose(entry("a", "c".repeat(64)), "ci", 2)
        after.propose(entry("d", "d".repeat(64)), "ci", 2)
        val diff = diffManifests(before, after)
        assertEquals(listOf("d"), diff.added)
        assertEquals(listOf("b"), diff.removed)
        assertEquals(listOf("a"), diff.contentChanged)
    }

    @Test
    fun goldenVerifierBytes() {
        val bytes = "fake-png-bytes".encodeToByteArray()
        val e = entry("x", ContentHash.sha256Hex(bytes))
        assertEquals(QaVerdict.PASS, GoldenVerifier.verifyBytes(e, bytes).verdict)
        assertEquals(
            QaVerdict.FAIL,
            GoldenVerifier.verifyBytes(e, "other".encodeToByteArray()).verdict,
        )
    }

    @Test
    fun deltaEKnownValues() {
        val black = ArgbFrame.packArgb(255, 0, 0, 0)
        val white = ArgbFrame.packArgb(255, 255, 255, 255)
        assertEquals(0.0, ColorQa.deltaE(black, black), 1e-9)
        assertTrue(ColorQa.deltaE(black, white) > 90.0)
        val red = ArgbFrame.packArgb(255, 255, 0, 0)
        val nearRed = ArgbFrame.packArgb(255, 250, 5, 5)
        assertTrue(ColorQa.deltaE(red, nearRed) < 3.0)
    }

    @Test
    fun labAndHslConversions() {
        val whiteLab = ColorQa.toLab(ArgbFrame.packArgb(255, 255, 255, 255))
        assertEquals(100.0, whiteLab.l, 0.5)
        val redHsl = ColorQa.toHsl(ArgbFrame.packArgb(255, 255, 0, 0))
        assertEquals(0.0, redHsl.hueDegrees, 1.0)
        assertEquals(1.0, redHsl.saturation, 1e-9)
        assertEquals(20.0, ColorQa.hueDistance(350.0, 10.0), 1e-9)
        assertEquals(
            ArgbFrame.packArgb(255, 0xFF, 0xC3, 0x00),
            ColorQa.parseHexColor("#FFC300"),
        )
        assertEquals("#FFC300", ColorQa.toHexColor(ArgbFrame.packArgb(255, 0xFF, 0xC3, 0x00)))
    }

    @Test
    fun paletteCompliance() {
        val navy = ArgbFrame.packArgb(255, 0x0A, 0x11, 0x28)
        val yellow = ArgbFrame.packArgb(255, 0xFF, 0xC3, 0x00)
        val onPalette = ArgbFrame.of(64, 64) { x, _ -> if (x < 32) navy else yellow }
        assertEquals(
            QaVerdict.PASS,
            ColorQa.paletteCompliance(onPalette, listOf(navy, yellow)).verdict,
        )
        val offPalette = ArgbFrame.solid(64, 64, ArgbFrame.packArgb(255, 0, 255, 0))
        assertEquals(
            QaVerdict.FAIL,
            ColorQa.paletteCompliance(offPalette, listOf(navy, yellow)).verdict,
        )
        val dominant = ColorQa.dominantColors(onPalette, topN = 2)
        assertEquals(2, dominant.size)
        assertTrue(abs(dominant[0].second - 0.5) < 0.1)
    }

    @Test
    fun mediaSpecValidation() {
        val good =
            MediaInfo(
                container = "mp4",
                width = 1080,
                height = 1920,
                fpsNumerator = 30,
                fpsDenominator = 1,
                durationMs = 45_000,
                videoCodec = "h264",
                audioCodec = "aac",
                videoBitrateKbps = 8000.0,
                audioBitrateKbps = 128.0,
                audioSampleRateHz = 48_000,
                audioChannels = 2,
                keyframeIntervalFrames = 30,
                fileSizeBytes = 40_000_000,
            )
        assertEquals(
            QaVerdict.PASS,
            MediaQa.validate(good, MediaSpec.REEL_1080x1920).verdict,
        )
        val bad = good.copy(width = 720, height = 1280, audioCodec = null, rotationDegrees = 90)
        val result = MediaQa.validate(bad, MediaSpec.REEL_1080x1920)
        assertEquals(QaVerdict.FAIL, result.verdict)
        assertTrue(result.message.contains("720x1280"))
        assertTrue(result.message.contains("missing audio"))
    }

    @Test
    fun avSyncAndFrameCount() {
        assertEquals(QaVerdict.PASS, MediaQa.avSyncDrift(45_000, 45_020).verdict)
        assertEquals(QaVerdict.FAIL, MediaQa.avSyncDrift(45_000, 45_500).verdict)
        assertEquals(
            QaVerdict.PASS,
            MediaQa.frameCountConsistency(1350, 30.0, 45_000).verdict,
        )
        assertEquals(
            QaVerdict.FAIL,
            MediaQa.frameCountConsistency(1000, 30.0, 45_000).verdict,
        )
    }

    @Test
    fun captionValidationCatchesFastCues() {
        val good =
            listOf(
                CaptionCue(0, 0, 2000, listOf("Hola mundo")),
                CaptionCue(1, 2200, 4200, listOf("Esto es una prueba")),
            )
        assertEquals(QaVerdict.PASS, CaptionQa.validate(good).verdict)
        val fast =
            listOf(
                CaptionCue(0, 0, 400, listOf("Demasiado texto para tan poco tiempo en pantalla")),
            )
        val result = CaptionQa.validate(fast)
        assertEquals(QaVerdict.FAIL, result.verdict)
        assertTrue(result.message.contains("chars/s"))
    }

    @Test
    fun captionOverlapAndKaraokeSync() {
        val overlapping =
            listOf(
                CaptionCue(0, 0, 2000, listOf("uno")),
                CaptionCue(1, 1500, 3500, listOf("dos")),
            )
        assertEquals(QaVerdict.FAIL, CaptionQa.validate(overlapping).verdict)

        val karaoke =
            CaptionCue(
                0,
                0,
                2000,
                listOf("hola mundo"),
                words =
                    listOf(
                        CaptionWord("hola", 0, 900),
                        CaptionWord("mundo", 1000, 1900),
                    ),
            )
        assertEquals(QaVerdict.PASS, CaptionQa.validate(listOf(karaoke)).verdict)
        val active = CaptionQa.activeWord(karaoke, 450)
        assertEquals(0, active!!.first)
        assertEquals(0.5, active.second, 0.01)
    }

    @Test
    fun speechCoverage() {
        val cues = listOf(CaptionCue(0, 0, 4000, listOf("texto")))
        val speech = listOf(0L..3999L)
        assertEquals(QaVerdict.PASS, CaptionQa.speechCoverage(cues, speech).verdict)
        val sparse = listOf(CaptionCue(0, 0, 1000, listOf("poco")))
        assertEquals(QaVerdict.FAIL, CaptionQa.speechCoverage(sparse, speech).verdict)
    }

    @Test
    fun srtRoundTrip() {
        val cues =
            listOf(
                CaptionCue(0, 0, 2000, listOf("Primera línea")),
                CaptionCue(1, 61_500, 64_000, listOf("Segunda", "con dos líneas")),
            )
        val srt = CaptionQa.toSrt(cues)
        assertTrue(srt.contains("00:01:01,500 --> 00:01:04,000"))
        val parsed = CaptionQa.parseSrt(srt)
        assertEquals(2, parsed.size)
        assertEquals(61_500L, parsed[1].startMs)
        assertEquals(listOf("Segunda", "con dos líneas"), parsed[1].lines)
        assertTrue(CaptionQa.toWebVtt(cues).startsWith("WEBVTT"))
    }

    @Test
    fun lineBreakingBalances() {
        val lines = CaptionQa.breakLines("una frase bastante larga para partir", 20)
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.length <= 20 })
        val quality =
            CaptionQa.lineBreakQuality(
                CaptionCue(0, 0, 1000, listOf("una frase bastante", "larga para partir")),
            )
        assertTrue(quality > 0.7, "quality $quality")
    }
}
