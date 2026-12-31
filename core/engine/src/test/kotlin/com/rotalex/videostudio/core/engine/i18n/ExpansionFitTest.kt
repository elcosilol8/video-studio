package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExpansionFitTest {
    @Test
    fun `expansion factors by direction`() {
        assertTrue(TextExpansion.factorVsEnglish("de") > 1.0)
        assertTrue(TextExpansion.factorVsEnglish("ja") < 1.0)
        assertEquals(1.0, TextExpansion.factorVsEnglish("en"))
        val english = "This is a fairly long sentence for testing purposes"
        val german = TextExpansion.estimateLength(english, Locales.EN, Locales.DE)
        val japanese = TextExpansion.estimateLength(english, Locales.EN, Locales.JA)
        assertTrue(german > english.length)
        assertTrue(japanese < english.length)
        // Same language: no change.
        assertEquals(
            english.length,
            TextExpansion.estimateLength(english, Locales.EN, Locales.EN_GB),
        )
        assertEquals(0, TextExpansion.estimateLength("", Locales.EN, Locales.DE))
    }

    @Test
    fun `short strings expand proportionally more`() {
        val shortRatio =
            TextExpansion
                .estimateLength("Save", Locales.EN, Locales.DE)
                .toDouble() / 4
        val longText = "Save the current project configuration to disk now please"
        val longRatio =
            TextExpansion
                .estimateLength(longText, Locales.EN, Locales.DE)
                .toDouble() / longText.length
        assertTrue(shortRatio > longRatio, "$shortRatio vs $longRatio")
    }

    @Test
    fun `budget recommendation covers worst target`() {
        val text = "Watch the full video now"
        val budget =
            TextExpansion.recommendedBudget(
                text,
                Locales.EN,
                listOf(Locales.DE, Locales.JA, Locales.ES),
            )
        val germanEstimate = TextExpansion.estimateLength(text, Locales.EN, Locales.DE)
        assertTrue(budget >= germanEstimate)
        assertTrue(TextExpansion.fitsBudget(text, Locales.EN, Locales.JA, 40))
        assertFalse(TextExpansion.fitsBudget(text, Locales.EN, Locales.DE, 10))
        val range = TextExpansion.estimateLengthRange(text, Locales.EN, Locales.DE)
        assertTrue(range.first <= range.last)
    }

    @Test
    fun `cue fit verdicts`() {
        val comfortable = SubtitleCue(0, 4000, "Hello world")
        val fits = SubtitleFit.assess(comfortable, Locales.EN, Locales.ES)
        assertEquals(FitVerdict.FITS, fits.verdict)

        val packed =
            SubtitleCue(
                0,
                2000,
                "This subtitle is already very long and packed with words galore",
            )
        val overflow = SubtitleFit.assess(packed, Locales.EN, Locales.DE)
        assertEquals(FitVerdict.OVERFLOW, overflow.verdict)
        assertTrue(overflow.reasons.isNotEmpty())
        assertTrue(overflow.predictedCps > 20.0)
        assertTrue(
            SubtitleFit.suggestedCueCount(
                overflow,
                SubtitleRules.fromProfile(LocaleProfiles.resolve(Locales.DE)),
            ) >= 2,
        )
    }

    @Test
    fun `track overflow fraction`() {
        val track =
            SubtitleTrack(
                Locales.EN,
                listOf(
                    SubtitleCue(0, 4000, "Hello world"),
                    SubtitleCue(
                        5000,
                        7000,
                        "This subtitle is already very long and packed with words galore",
                    ),
                ),
            )
        val fraction = SubtitleFit.overflowFraction(track, Locales.DE)
        assertEquals(0.5, fraction)
        assertEquals(
            0.0,
            SubtitleFit.overflowFraction(SubtitleTrack.empty(Locales.EN), Locales.DE),
        )
        val assessments = SubtitleFit.assessTrack(track, Locales.DE)
        assertEquals(FitVerdict.OVERFLOW, assessments.first().verdict)
    }

    @Test
    fun `voice fit and trimming`() {
        val segment =
            VoiceSegment(
                "Bueno, este, en realidad vamos a ver el video completo ahora mismo",
                Locales.ES_AR,
            )
        val tight = VoiceFit.assess(segment, slotMs = 1000)
        assertEquals(FitVerdict.OVERFLOW, tight.verdict)
        assertTrue(tight.rateNeeded > 1.0)
        val roomy = VoiceFit.assess(segment, slotMs = 60_000)
        assertEquals(FitVerdict.FITS, roomy.verdict)
        assertEquals(1.0, roomy.rateNeeded)

        val trimmed = VoiceFit.trimFillers(segment.text, Locales.ES_AR)
        assertFalse(trimmed.lowercase().contains("bueno"), trimmed)
        assertFalse(trimmed.lowercase().contains("en realidad"), trimmed)
        assertTrue(trimmed.lowercase().contains("vamos a ver el video"), trimmed)

        val english =
            VoiceFit.trimFillers(
                "Well, you know, this is basically the whole thing",
                Locales.EN_US,
            )
        assertFalse(english.lowercase().contains("you know"), english)
        assertTrue(english.contains("whole thing"), english)
    }

    @Test
    fun `trim to fit drops clauses when needed`() {
        val segment =
            VoiceSegment(
                "Vamos a ver el video completo, con todos los detalles importantes, " +
                    "y también los ejemplos finales de la semana pasada",
                Locales.ES_AR,
            )
        val slot = segment.estimatedMs() / 2
        val trimmed = VoiceFit.trimToFit(segment, slot)
        assertTrue(trimmed.text.length < segment.text.length)
        val fits = VoiceSegment("Hola mundo", Locales.ES_AR)
        assertEquals(fits, VoiceFit.trimToFit(fits, 60_000))
    }
}
