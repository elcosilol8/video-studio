package com.rotalex.videostudio.core.engine.a11y

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class AccessibilityTest {
    private fun ledgerWithGaps(): SemanticLedger =
        SemanticLedger(
            listOf(
                SemanticEvent("d1", SemanticKind.DIALOGUE, TimeRange(0, 3000), "Hola a todos", "Ana"),
                SemanticEvent("v1", SemanticKind.VISUAL_ACTION, TimeRange(3200, 4200), "Ana abre la ventana"),
                SemanticEvent("d2", SemanticKind.DIALOGUE, TimeRange(7000, 10_000), "Seguimos", "Ana"),
                SemanticEvent("t1", SemanticKind.ON_SCREEN_TEXT, TimeRange(10_200, 11_000), "Capítulo dos"),
            ),
            timelineMs = 14_000,
        )

    @Test
    fun `audio description places narration in dialogue gaps`() {
        val plan = AudioDescription.plan(ledgerWithGaps())
        assertTrue(plan.utterances.isNotEmpty())
        assertTrue(plan.unplaced.isEmpty(), "unplaced: ${plan.unplaced}")
        for (utterance in plan.utterances) {
            assertTrue(utterance.fits)
            // Must not overlap dialogue.
            assertFalse(utterance.range.overlaps(TimeRange(0, 3000)))
            assertFalse(utterance.range.overlaps(TimeRange(7000, 10_000)))
        }
        assertTrue(AudioDescription.validate(plan, ledgerWithGaps()).isEmpty())
    }

    @Test
    fun `audio description reports unplaceable critical content`() {
        val ledger =
            SemanticLedger(
                listOf(
                    SemanticEvent("d1", SemanticKind.DIALOGUE, TimeRange(0, 10_000), "habla sin parar", "Ana"),
                    SemanticEvent(
                        "v1",
                        SemanticKind.IMPORTANT_VISUAL,
                        TimeRange(2000, 3000),
                        "una explosión enorme destruye el puente entero",
                        null,
                        SemanticPriority.CRITICAL,
                    ),
                ),
                timelineMs = 10_000,
            )
        val plan = AudioDescription.plan(ledger)
        assertEquals(1, plan.unplaced.size)
        assertFalse(plan.complete)
        val extended =
            AudioDescription.plan(
                ledger,
                AdOptions(delivery = AdDelivery.EXTENDED),
            )
        assertTrue(extended.utterances.isNotEmpty())
        assertTrue(extended.unplaced.isEmpty())
    }

    @Test
    fun `speech estimation scales with rate and punctuation`() {
        val slow = AudioDescription.estimateSpeechMs("uno dos tres cuatro cinco", 120.0)
        val fast = AudioDescription.estimateSpeechMs("uno dos tres cuatro cinco", 240.0)
        assertTrue(slow > fast)
        assertEquals(0L, AudioDescription.estimateSpeechMs("", 160.0))
        val withPauses = AudioDescription.estimateSpeechMs("uno, dos. Tres.", 160.0)
        val without = AudioDescription.estimateSpeechMs("uno dos tres", 160.0)
        assertTrue(withPauses > without)
    }

    @Test
    fun `split and shorten description`() {
        val options = AdOptions(maxUtteranceMs = 2000)
        val long = "Primera frase larga de la descripción. Segunda frase también larga. Tercera para cerrar."
        val pieces = AudioDescription.splitForSpeech(long, options)
        assertTrue(pieces.size >= 2)
        val shortened = AudioDescription.shortenToFit("Ana entra, mira la mesa, toma el libro rojo", 900)
        assertNotNull(shortened)
        assertTrue(AudioDescription.estimateSpeechMs(shortened!!, 160.0) <= 900)
        assertNull(AudioDescription.shortenToFit("una frase larguísima sin comas que no entra", 100))
    }

    @Test
    fun `flash qa passes calm sequence and fails strobe`() {
        val calm =
            (0..30).map { i ->
                FrameSample(i * 100L, Rgb(0.2 + i * 0.005, 0.2, 0.3))
            }
        assertTrue(FlashQa.analyze(calm).passes)

        val strobe =
            (0..40).map { i ->
                FrameSample(i * 80L, if (i % 2 == 0) Rgb.WHITE else Rgb.BLACK)
            }
        val report = FlashQa.analyze(strobe)
        assertFalse(report.passes)
        assertTrue(report.generalFlashViolation)
        assertTrue(report.maxFlashesInOneSecond > 3)
        assertNotNull(report.worstWindowStartMs)
        assertTrue(FlashQa.slowdownFactor(report) > 1.0)
    }

    @Test
    fun `flash qa ignores small area flashes`() {
        val smallArea =
            (0..40).map { i ->
                FrameSample(i * 80L, if (i % 2 == 0) Rgb.WHITE else Rgb.BLACK, flashingAreaRatio = 0.1)
            }
        assertTrue(FlashQa.analyze(smallArea).passes)
    }

    @Test
    fun `red flash detection`() {
        val red = Rgb(1.0, 0.0, 0.0)
        assertTrue(red.isSaturatedRed)
        assertFalse(Rgb(0.5, 0.5, 0.5).isSaturatedRed)
        val sequence =
            (0..40).map { i ->
                FrameSample(i * 80L, if (i % 2 == 0) red else Rgb.BLACK)
            }
        val report = FlashQa.analyze(sequence)
        assertTrue(report.flashes.any { it.redFlash })
    }

    @Test
    fun `contrast ratio known values and repair`() {
        assertEquals(21.0, FlashQa.contrastRatio(Rgb.WHITE, Rgb.BLACK), 0.01)
        assertEquals(1.0, FlashQa.contrastRatio(Rgb.WHITE, Rgb.WHITE), 0.001)
        val report = FlashQa.contrast(Rgb.ofHex(0x777777), Rgb.WHITE)
        assertFalse(report.passesAA)
        val repaired = FlashQa.repairContrast(Rgb.ofHex(0x777777), Rgb.WHITE, 4.5)
        assertNotNull(repaired)
        assertTrue(FlashQa.contrastRatio(repaired!!, Rgb.WHITE) >= 4.5)
        // Already compliant stays unchanged.
        assertEquals(Rgb.BLACK, FlashQa.repairContrast(Rgb.BLACK, Rgb.WHITE, 4.5))
    }

    @Test
    fun `luminance ordering`() {
        assertTrue(Rgb.WHITE.luminance > Rgb(0.5, 0.5, 0.5).luminance)
        assertTrue(Rgb(0.5, 0.5, 0.5).luminance > Rgb.BLACK.luminance)
        assertEquals(0.0, Rgb.BLACK.luminance, 1e-9)
        assertEquals(1.0, Rgb.WHITE.luminance, 1e-9)
    }

    @Test
    fun `calm variant clamps motion and removes shake and flashes`() {
        val segments =
            listOf(
                MotionSegment(
                    "s1",
                    TimeRange(0, 2000),
                    peakVelocityPxPerSec = 2000.0,
                    peakAccelerationPxPerSec2 = 9000.0,
                    rotationDegPerSec = 120.0,
                    scaleChangePerSec = 1.5,
                    flashCount = 8,
                    cameraShakeAmplitudePx = 18.0,
                ),
                MotionSegment("s2", TimeRange(2000, 4000), peakVelocityPxPerSec = 100.0, peakAccelerationPxPerSec2 = 200.0),
            )
        val plan = CalmVariant.plan(segments)
        val first = plan.segments.first()
        assertTrue(first.velocityPxPerSec <= 240.0)
        assertEquals(0, first.flashCount)
        assertEquals(0.0, first.cameraShakeAmplitudePx)
        assertTrue(first.timeStretchFactor > 1.0)
        assertFalse(plan.alreadyCalm)
        assertTrue(plan.adjustments.isNotEmpty())
        assertTrue(CalmVariant.manifestLines(plan).isNotEmpty())
    }

    @Test
    fun `calm variant essential motion relaxes limits`() {
        val essential =
            MotionSegment(
                "progress",
                TimeRange(0, 1000),
                400.0,
                100.0,
                essential = true,
            )
        val plan = CalmVariant.plan(listOf(essential))
        // 240 * 1.5 = 360 cap for essential motion.
        assertEquals(360.0, plan.segments.first().velocityPxPerSec, 0.001)
    }

    @Test
    fun `calm ease endpoints and monotonicity`() {
        assertEquals(0.0, CalmVariant.calmEase(0.0))
        assertEquals(1.0, CalmVariant.calmEase(1.0))
        var previous = -1.0
        for (i in 0..20) {
            val value = CalmVariant.calmEase(i / 20.0)
            assertTrue(value >= previous)
            previous = value
        }
        assertEquals(0.5, CalmVariant.calmEase(0.5), 1e-9)
    }

    @Test
    fun `vestibular risk ranks rotation and shake high`() {
        val calm = MotionSegment("a", TimeRange(0, 1000), 50.0, 100.0)
        val wild =
            MotionSegment(
                "b",
                TimeRange(0, 1000),
                1500.0,
                5000.0,
                rotationDegPerSec = 90.0,
                scaleChangePerSec = 1.0,
                cameraShakeAmplitudePx = 24.0,
            )
        assertTrue(CalmVariant.vestibularRisk(wild) > CalmVariant.vestibularRisk(calm))
        assertEquals(
            "b",
            CalmVariant
                .riskiest(listOf(calm, wild))
                .first()
                .first.sceneId,
        )
    }

    @Test
    fun `webvtt round trip`() {
        val cues =
            listOf(
                CaptionCue(0, TimeRange(0, 2000), listOf("Hola mundo")),
                CaptionCue(1, TimeRange(2500, 5000), listOf("Segunda línea", "con dos renglones")),
            )
        val vtt = SubtitleExport.toWebVtt(cues, mapOf("Language" to "es"))
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:02.500 --> 00:00:05.000"))
        val parsed = SubtitleExport.parse(vtt)
        assertEquals(SubtitleFormat.WEBVTT, parsed.format)
        assertEquals("es", parsed.metadata["Language"])
        assertEquals(2, parsed.cues.size)
        assertEquals("Hola mundo", parsed.cues[0].text)
        assertEquals(TimeRange(2500, 5000), parsed.cues[1].range)
        assertEquals(2, parsed.cues[1].lines.size)
    }

    @Test
    fun `srt round trip and timestamp parsing`() {
        val cues = listOf(CaptionCue(0, TimeRange(61_500, 64_000), listOf("Hola")))
        val srt = SubtitleExport.toSrt(cues)
        assertTrue(srt.contains("00:01:01,500 --> 00:01:04,000"))
        val parsed = SubtitleExport.parse(srt)
        assertEquals(SubtitleFormat.SRT, parsed.format)
        assertEquals(TimeRange(61_500, 64_000), parsed.cues.first().range)
        assertEquals(61_500L, SubtitleExport.parseTimestamp("01:01.500"))
        assertEquals(3_723_004L, SubtitleExport.parseTimestamp("01:02:03,004"))
        assertEquals("01:02:03.004", SubtitleExport.vttTimestamp(3_723_004L))
    }

    @Test
    fun `subtitle parse tolerates bom crlf notes and settings`() {
        val content =
            "\uFEFFWEBVTT\r\n\r\nNOTE comentario\r\n\r\n1\r\n" +
                "00:00:01.000 --> 00:00:03.000 align:center\r\nHola <b>mundo</b>\r\n"
        val parsed = SubtitleExport.parse(content)
        assertEquals(1, parsed.cues.size)
        assertEquals("Hola mundo", parsed.cues.first().text)
    }

    @Test
    fun `subtitle shift scale and validate`() {
        val cues =
            listOf(
                CaptionCue(0, TimeRange(1000, 2000), listOf("a")),
                CaptionCue(1, TimeRange(1500, 2500), listOf("b")),
            )
        assertTrue(SubtitleExport.validate(cues).isNotEmpty())
        assertTrue(SubtitleExport.validate(cues, allowedOverlapMs = 600).isEmpty())
        val shifted = SubtitleExport.shift(cues, -2000)
        assertEquals(0L, shifted.first().range.startMs)
        val scaled = SubtitleExport.scale(cues, 2.0)
        assertEquals(TimeRange(2000, 4000), scaled.first().range)
        assertTrue(abs(SubtitleExport.frameRateFactor(25.0, 23.976) - 1.0427) < 0.001)
    }
}
