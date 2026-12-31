package com.rotalex.videostudio.core.engine.a11y

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CaptionsTest {
    private fun words(
        text: String,
        startMs: Long = 0L,
        wordMs: Long = 400L,
        speaker: String? = "Ana",
    ): List<TimedWord> =
        text.split(" ").mapIndexed { index, word ->
            TimedWord(word, startMs + index * wordMs, startMs + (index + 1) * wordMs, speaker)
        }

    @Test
    fun `time range algebra`() {
        val a = TimeRange(100, 500)
        val b = TimeRange(400, 900)
        assertEquals(400L, a.durationMs)
        assertTrue(a.overlaps(b))
        assertEquals(TimeRange(400, 500), a.intersect(b))
        assertEquals(TimeRange(100, 900), a.union(b))
        assertEquals(0L, a.gapTo(b))
        assertEquals(300L, TimeRange(0, 100).gapTo(TimeRange(400, 500)))
        assertNull(TimeRange(0, 100).intersect(TimeRange(200, 300)))
        assertTrue(a.contains(100))
        assertFalse(a.contains(500))
        assertEquals(TimeRange(0, 400), a.shifted(-300))
        assertEquals(TimeRange(0, 700), a.expanded(200))
    }

    @Test
    fun `ledger sorts, filters and finds gaps`() {
        val ledger =
            SemanticLedger(
                listOf(
                    SemanticEvent("d2", SemanticKind.DIALOGUE, TimeRange(5000, 8000), "segunda parte", "Ana"),
                    SemanticEvent("d1", SemanticKind.DIALOGUE, TimeRange(0, 3000), "primera parte", "Ana"),
                    SemanticEvent("v1", SemanticKind.VISUAL_ACTION, TimeRange(3200, 4800), "abre la puerta"),
                ),
                timelineMs = 10_000,
            )
        assertEquals(listOf("d1", "v1", "d2"), ledger.events.map { it.id })
        assertEquals(listOf("Ana"), ledger.speakers())
        assertEquals(2, ledger.captionEvents().size)
        assertEquals(1, ledger.descriptionEvents().size)
        val gaps = ledger.gaps(setOf(SemanticKind.DIALOGUE), minGapMs = 1000)
        assertEquals(listOf(TimeRange(3000, 5000), TimeRange(8000, 10_000)), gaps)
        assertEquals(1, ledger.at(3500).size)
        assertEquals("v1", ledger.at(3500).first().id)
    }

    @Test
    fun `ledger validation catches empty captions and overlaps`() {
        val ledger =
            SemanticLedger(
                listOf(
                    SemanticEvent("a", SemanticKind.DIALOGUE, TimeRange(0, 2000), "", "Ana", SemanticPriority.CRITICAL),
                    SemanticEvent("b", SemanticKind.DIALOGUE, TimeRange(1000, 3000), "hola", "Beto"),
                    SemanticEvent("c", SemanticKind.DIALOGUE, TimeRange(4000, 5000), "sin hablante"),
                ),
                timelineMs = 6000,
            )
        val codes = ledger.validate().map { it.code }
        assertTrue("empty-caption-text" in codes)
        assertTrue("overlapping-dialogue" in codes)
        assertTrue("dialogue-without-speaker" in codes)
        assertEquals(listOf("a"), ledger.coverage().uncoveredCriticalIds)
    }

    @Test
    fun `ledger coalesce merges adjacent same speaker`() {
        val ledger =
            SemanticLedger(
                listOf(
                    SemanticEvent("a", SemanticKind.DIALOGUE, TimeRange(0, 1000), "hola", "Ana"),
                    SemanticEvent("b", SemanticKind.DIALOGUE, TimeRange(1100, 2000), "mundo", "Ana"),
                    SemanticEvent("c", SemanticKind.DIALOGUE, TimeRange(5000, 6000), "lejos", "Ana"),
                ),
                timelineMs = 7000,
            )
        val merged = ledger.coalesce(maxGapMs = 200)
        assertEquals(2, merged.events.size)
        assertEquals("hola mundo", merged.events.first().text)
        assertEquals(TimeRange(0, 2000), merged.events.first().range)
    }

    @Test
    fun `ledger fingerprint is deterministic and content sensitive`() {
        fun build(text: String) =
            SemanticLedger(
                listOf(SemanticEvent("a", SemanticKind.DIALOGUE, TimeRange(0, 1000), text, "Ana")),
                timelineMs = 2000,
            )
        assertEquals(build("hola").fingerprint(), build("hola").fingerprint())
        assertTrue(build("hola").fingerprint() != build("chau").fingerprint())
    }

    @Test
    fun `segmenter produces feasible cues for normal speech`() {
        val input = words("Este es un ejemplo de subtitulado accesible para todas las personas que miran el video")
        val result = CaptionSegmenter.segment(input)
        assertTrue(result.cues.isNotEmpty())
        assertFalse(result.relaxed)
        for (cue in result.cues) {
            assertTrue(cue.lines.size <= 2, "cue ${cue.index} has ${cue.lines.size} lines")
            assertTrue(cue.lines.all { it.length <= 42 }, "line too long: ${cue.lines}")
            assertTrue(cue.range.durationMs >= 900, "cue too short: ${cue.range}")
        }
        val rejoined = result.cues.joinToString(" ") { it.text.replace("\n", " ") }
        assertEquals(input.joinToString(" ") { it.text }, rejoined)
    }

    @Test
    fun `segmenter cuts at speaker change`() {
        val ana = words("Hola como estas hoy", speaker = "Ana")
        val beto = words("Muy bien gracias por preguntar", startMs = 1600, speaker = "Beto")
        val result = CaptionSegmenter.segment(ana + beto)
        assertTrue(result.cues.size >= 2)
        assertTrue(
            result.cues.none { cue ->
                cue.text.contains("Hola") && cue.text.contains("Muy")
            },
        )
    }

    @Test
    fun `segmenter prefers sentence boundaries`() {
        val input =
            words(
                "Primera frase completa y clara. Segunda frase tambien completa. Tercera frase para cerrar el ejemplo.",
                wordMs = 350,
            )
        val result = CaptionSegmenter.segment(input)
        val firstCueText =
            result.cues
                .first()
                .text
                .replace("\n", " ")
        assertTrue(
            firstCueText.endsWith(".") || result.cues.size == 1,
            "first cue should end at sentence boundary: $firstCueText",
        )
    }

    @Test
    fun `segmenter relaxes instead of dropping a huge word`() {
        val huge = "x".repeat(120)
        val input = listOf(TimedWord(huge, 0, 5000, "Ana"))
        val result = CaptionSegmenter.segment(input)
        assertEquals(1, result.cues.size)
        assertTrue(result.cues.first().charCount > 0)
    }

    @Test
    fun `segmenter empty input`() {
        val result = CaptionSegmenter.segment(emptyList())
        assertTrue(result.cues.isEmpty())
        assertEquals(0.0, result.totalCost)
    }

    @Test
    fun `break lines balances and respects limits`() {
        val lines = CaptionSegmenter.breakLines("uno dos tres cuatro cinco seis siete ocho", 22, 2)
        assertNotNull(lines)
        assertTrue(lines!!.all { it.length <= 22 })
        assertEquals(2, lines.size)
        assertNull(CaptionSegmenter.breakLines("uno dos tres cuatro cinco seis siete ocho nueve diez", 10, 2))
        assertEquals(listOf("hola"), CaptionSegmenter.breakLines("hola", 42, 2))
    }

    @Test
    fun `sdh captions label speakers and bracket sounds`() {
        val ledger =
            SemanticLedger(
                listOf(
                    SemanticEvent("d1", SemanticKind.DIALOGUE, TimeRange(0, 3000), "Hola, ¿cómo estás?", "Ana"),
                    SemanticEvent("s1", SemanticKind.SOUND_EFFECT, TimeRange(3200, 4000), "puerta que se cierra"),
                    SemanticEvent("m1", SemanticKind.MUSIC, TimeRange(4200, 6000), "música tensa"),
                    SemanticEvent("d2", SemanticKind.DIALOGUE, TimeRange(6200, 9000), "Todo bien por acá.", "Beto"),
                ),
                timelineMs = 10_000,
            )
        val cues = SdhCaptions.fromLedger(ledger)
        assertTrue(cues.any { it.text.contains("ANA:") }, "speaker label missing: ${cues.map { it.text }}")
        assertTrue(cues.any { it.text.contains("[puerta que se cierra]") })
        assertTrue(cues.any { it.text.contains("♪") })
        assertTrue(cues.any { it.text.contains("BETO:") })
        assertEquals(cues.indices.toList(), cues.map { it.index })
    }

    @Test
    fun `cps analysis and repair`() {
        val fast = CaptionCue(0, TimeRange(0, 1000), listOf("x".repeat(40)))
        val slow = CaptionCue(1, TimeRange(5000, 9000), listOf("hola mundo"))
        val report = SdhCaptions.analyze(listOf(fast, slow))
        assertEquals(1, report.tooFastCount)
        assertFalse(report.passes)
        assertEquals(ReadingVerdict.TOO_FAST, SdhCaptions.verdict(fast))
        assertEquals(ReadingVerdict.COMFORTABLE, SdhCaptions.verdict(slow))
        assertEquals(2000L, SdhCaptions.requiredDurationMs(40, 20.0))

        val tight =
            listOf(
                CaptionCue(0, TimeRange(0, 1000), listOf("x".repeat(40))),
                CaptionCue(1, TimeRange(4000, 6000), listOf("segunda")),
            )
        val (repaired, unrepaired) = SdhCaptions.repairTiming(tight)
        assertTrue(unrepaired.isEmpty())
        assertTrue(repaired.first().range.durationMs >= 2000)
    }

    @Test
    fun `repair reports unrepairable cues without shifting`() {
        val cues =
            listOf(
                CaptionCue(0, TimeRange(0, 1000), listOf("x".repeat(60))),
                CaptionCue(1, TimeRange(1100, 3000), listOf("pegada")),
            )
        val (_, unrepaired) = SdhCaptions.repairTiming(cues, allowShift = false)
        assertEquals(listOf(0), unrepaired)
        val (shifted, unrepairedShift) = SdhCaptions.repairTiming(cues, allowShift = true)
        assertTrue(unrepairedShift.isEmpty())
        assertTrue(shifted[1].range.startMs > 1100)
    }

    @Test
    fun `pseudo words preserve text and timing bounds`() {
        val event =
            SemanticEvent(
                "d",
                SemanticKind.DIALOGUE,
                TimeRange(1000, 5000),
                "uno dos tres cuatro",
                "Ana",
            )
        val pseudo = SdhCaptions.pseudoWords(event)
        assertEquals(listOf("uno", "dos", "tres", "cuatro"), pseudo.map { it.text })
        assertEquals(1000L, pseudo.first().startMs)
        assertEquals(5000L, pseudo.last().endMs)
        assertTrue(pseudo.zipWithNext().all { (a, b) -> b.startMs >= a.startMs })
    }

    @Test
    fun `non speech detection and plain text`() {
        assertTrue(SdhCaptions.isNonSpeechCue("[timbre]"))
        assertTrue(SdhCaptions.isNonSpeechCue("♪ música ♪"))
        assertFalse(SdhCaptions.isNonSpeechCue("Hola mundo"))
        val cue = CaptionCue(0, TimeRange(0, 2000), listOf("ANA: Hola mundo"))
        assertEquals("Hola mundo", SdhCaptions.plainText(cue))
    }

    @Test
    fun `constraints validate ranges`() {
        assertThrows(IllegalArgumentException::class.java) { CaptionConstraints(maxCharsPerLine = 5) }
        assertThrows(IllegalArgumentException::class.java) { CaptionConstraints(maxLines = 9) }
        assertEquals(84, CaptionConstraints().maxCharsPerCue)
    }
}
