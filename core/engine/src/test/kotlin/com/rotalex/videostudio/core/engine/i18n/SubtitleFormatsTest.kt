package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubtitleCueTest {
    private fun cue(
        start: Long,
        end: Long,
        text: String,
        speaker: String? = null,
    ) = SubtitleCue(start, end, text, speaker)

    @Test
    fun `cue measurements`() {
        val cue = cue(1000, 3000, "Hola mundo\ncruel")
        assertEquals(2000, cue.durationMs)
        assertEquals(listOf("Hola mundo", "cruel"), cue.lines)
        assertEquals("Hola mundo cruel", cue.plainOneLine)
        assertEquals(15, cue.charCount)
        assertEquals(7.5, cue.charsPerSecond)
        assertTrue(cue.contains(1500))
        assertFalse(cue.contains(3000))
        assertTrue(cue.overlaps(cue(2500, 4000, "x")))
        assertFalse(cue.overlaps(cue(3000, 4000, "x")))
        assertEquals(500, cue.gapTo(cue(3500, 4000, "x")))
    }

    @Test
    fun `markup stripping`() {
        val cue = cue(0, 1000, "<i>Hola</i> &amp; <b>mundo</b>")
        assertEquals("Hola & mundo", cue.plainText)
        assertEquals("Ana", SubtitleMarkup.voiceSpeaker("<v Ana>Hola</v>"))
        assertNull(SubtitleMarkup.voiceSpeaker("Hola"))
        assertEquals(listOf("i", "b"), SubtitleMarkup.tagsIn("<i>a</i><b>b</b>"))
        assertEquals("&lt;hola&gt;", SubtitleMarkup.escapeVtt("<hola>"))
    }

    @Test
    fun `shift clamps at zero`() {
        val cue = cue(1000, 2000, "x")
        assertEquals(1500, cue.shifted(500).startMs)
        assertEquals(0, cue.shifted(-5000).startMs)
        assertEquals(1000, cue.shifted(-5000).endMs)
    }

    @Test
    fun `split divides text proportionally`() {
        val cue = cue(0, 4000, "uno dos tres cuatro cinco seis")
        val parts = cue.splitAt(2000)
        assertEquals(2, parts.size)
        assertEquals(0, parts[0].startMs)
        assertEquals(2000, parts[0].endMs)
        assertEquals(2000, parts[1].startMs)
        assertEquals(4000, parts[1].endMs)
        assertEquals(
            "uno dos tres cuatro cinco seis",
            parts.joinToString(" ") { it.text },
        )
        assertEquals(1, cue.splitAt(0).size)
        assertEquals(1, cue(0, 1000, "solo").splitAt(500).size)
        assertEquals(3, cue.splitInto(3).size)
    }

    @Test
    fun `timecodes`() {
        assertEquals("01:02:03,456", Timecodes.formatSrt(3_723_456))
        assertEquals("01:02:03.456", Timecodes.formatVtt(3_723_456))
        assertEquals("02:03.456", Timecodes.formatVttShort(123_456))
        assertEquals("1:02:03.45", Timecodes.formatAss(3_723_456))
        assertEquals(3_723_456L, Timecodes.parse("01:02:03,456"))
        assertEquals(3_723_456L, Timecodes.parse("01:02:03.456"))
        assertEquals(123_456L, Timecodes.parse("02:03.456"))
        assertEquals(12_500L, Timecodes.parse("12.5"))
        assertNull(Timecodes.parse("bogus"))
        assertNull(Timecodes.parse("01:99:03.456"))
        assertNull(Timecodes.parse(""))
    }
}

class SubtitleTrackTest {
    private fun track(): SubtitleTrack =
        SubtitleTrack(
            Locales.ES_AR,
            listOf(
                SubtitleCue(4000, 6000, "Tercero", "Ana"),
                SubtitleCue(0, 2000, "Primero", "Ana"),
                SubtitleCue(2100, 3900, "Segundo", "Beto"),
            ),
        )

    @Test
    fun `construction sorts cues`() {
        val track = track()
        assertEquals(listOf("Primero", "Segundo", "Tercero"), track.cues.map { it.text })
        assertEquals(6000, track.durationMs)
        assertEquals(listOf("Ana", "Beto"), track.speakers())
        assertEquals("Segundo", track.cuesAt(2500).single().text)
        assertTrue(track.cuesAt(2050).isEmpty())
        assertEquals("Tercero", track.nextCue(3950)?.text)
        assertEquals(2, track.cuesInRange(1500, 4000).size)
    }

    @Test
    fun `statistics`() {
        val stats = track().statistics()
        assertEquals(3, stats.cueCount)
        assertEquals(5800, stats.totalCueMs)
        assertEquals(0, stats.overlapCount)
        assertTrue(stats.coverageFraction > 0.9)
        assertEquals(0, SubtitleTrack.empty(Locales.EN).statistics().cueCount)
    }

    @Test
    fun `drift correction and fps conversion`() {
        val track = track()
        // Subtitle 0..6000 maps onto video 1000..13000 (2x stretch).
        val corrected = track.driftCorrected(0, 1000, 6000, 13000)
        assertEquals(1000, corrected.cues.first().startMs)
        assertEquals(13000, corrected.durationMs)
        // 25fps timings played at 23.976 run longer.
        val converted = track.fpsConverted(25.0, 23.976)
        assertTrue(converted.durationMs > track.durationMs)
        val back = converted.fpsConverted(23.976, 25.0)
        assertTrue(kotlin.math.abs(back.durationMs - track.durationMs) <= 2)
    }

    @Test
    fun `merge adjacent same speaker`() {
        val track =
            SubtitleTrack(
                Locales.ES,
                listOf(
                    SubtitleCue(0, 1000, "Hola", "Ana"),
                    SubtitleCue(1100, 2000, "mundo", "Ana"),
                    SubtitleCue(2100, 3000, "Chau", "Beto"),
                ),
            )
        val merged = track.mergeAdjacent(maxGapMs = 200)
        assertEquals(2, merged.size)
        assertEquals("Hola mundo", merged.cues[0].text)
        assertEquals(2000, merged.cues[0].endMs)
        assertEquals(3, track.mergeAdjacent(maxGapMs = 50).size)
    }

    @Test
    fun `extend into gaps and fix overlaps`() {
        val track =
            SubtitleTrack(
                Locales.ES,
                listOf(
                    SubtitleCue(0, 1000, "Uno"),
                    SubtitleCue(3000, 4000, "Dos"),
                ),
            )
        val extended = track.extendIntoGaps(maxExtensionMs = 5000, minGapMs = 100)
        assertEquals(2900, extended.cues[0].endMs)

        val overlapping =
            SubtitleTrack(
                Locales.ES,
                listOf(
                    SubtitleCue(0, 2000, "Uno"),
                    SubtitleCue(1500, 3000, "Dos"),
                ),
            )
        assertEquals(1, overlapping.overlaps().size)
        val fixed = overlapping.fixOverlaps()
        assertEquals(1500, fixed.cues[0].endMs)
        assertTrue(fixed.overlaps().isEmpty())
    }

    @Test
    fun `slice and retime like reference`() {
        val track = track()
        assertEquals(1, track.slice(0, 2000).size)
        val clipped = track.slice(1000, 5000, clip = true)
        assertEquals(1000, clipped.cues.first().startMs)
        val reference =
            SubtitleTrack(
                Locales.EN,
                listOf(
                    SubtitleCue(100, 900, "One"),
                    SubtitleCue(1000, 1900, "Two"),
                    SubtitleCue(2000, 2900, "Three"),
                ),
            )
        val retimed = track.retimedLike(reference)
        assertEquals(100, retimed.cues[0].startMs)
        assertEquals("Primero", retimed.cues[0].text)
    }

    @Test
    fun `track selection`() {
        val tracks =
            listOf(
                SubtitleTrack(Locales.EN_US, listOf(SubtitleCue(0, 1, "hi"))),
                SubtitleTrack(Locales.ES_ES, listOf(SubtitleCue(0, 1, "hola"))),
                SubtitleTrack(Locales.ES_AR, listOf(SubtitleCue(0, 1, "che")), forced = true),
                SubtitleTrack(Locales.ES_MX, listOf(SubtitleCue(0, 1, "qué onda")), sdh = true),
            )
        // Exact locale but forced loses to a full track in another region.
        val selected = TrackSelector.select(tracks, Locales.ES_AR)
        assertEquals(Locales.ES_ES, selected?.locale)
        val sdh = TrackSelector.select(tracks, Locales.ES_AR, preferSdh = true)
        assertEquals(Locales.ES_MX, sdh?.locale)
        assertNull(TrackSelector.select(tracks, Locales.JA))
        val noForced =
            TrackSelector.select(
                tracks,
                Locales.ES_AR,
                allowForced = false,
            )
        assertFalse(noForced!!.forced)
    }
}

class SrtFormatTest {
    private val sample =
        """
        1
        00:00:01,000 --> 00:00:03,500
        Hola mundo

        2
        00:00:04,000 --> 00:00:06,000
        Segunda línea
        con continuación

        """.trimIndent()

    @Test
    fun `parses canonical srt`() {
        val result = SrtFormat.parse(sample, Locales.ES_AR)
        assertEquals(2, result.track.size)
        assertTrue(result.diagnostics.isEmpty(), result.diagnostics.toString())
        assertEquals(1000, result.track.cues[0].startMs)
        assertEquals(3500, result.track.cues[0].endMs)
        assertEquals("Segunda línea\ncon continuación", result.track.cues[1].text)
    }

    @Test
    fun `round trip`() {
        val parsed = SrtFormat.parse(sample, Locales.ES_AR).track
        val serialized = SrtFormat.serialize(parsed)
        val reparsed = SrtFormat.parse(serialized, Locales.ES_AR)
        assertEquals(parsed.cues, reparsed.track.cues)
        assertTrue(serialized.startsWith("1\n00:00:01,000 --> 00:00:03,500"))
    }

    @Test
    fun `recovers from messy files with diagnostics`() {
        val messy =
            "1\r\n00:00:01.000 --> 00:00:03.000 X1:10 X2:600 Y1:400 Y2:450\r\n" +
                "Con coordenadas\r\n\r\n" +
                "5\r\n00:00:05,000 --> 00:00:04,000\r\nInvertido\r\n\r\n" +
                "sin timing\r\n"
        val result = SrtFormat.parse(messy, Locales.ES)
        assertEquals(2, result.track.size)
        assertEquals("10", result.track.cues[0].settings["x1"])
        // Inverted cue is swapped, not dropped.
        assertEquals(4000, result.track.cues[1].startMs)
        val codes = result.diagnostics.map { it.code }
        assertTrue("dot-milliseconds" in codes, codes.toString())
        assertTrue("index-out-of-sequence" in codes, codes.toString())
        assertTrue("end-before-start" in codes, codes.toString())
    }

    @Test
    fun `speaker extraction is opt in`() {
        val text = "1\n00:00:01,000 --> 00:00:02,000\nANA: Hola a todos\n"
        val withSpeakers = SrtFormat.parse(text, Locales.ES, extractSpeakers = true)
        assertEquals("Ana", withSpeakers.track.cues[0].speaker)
        assertEquals("Hola a todos", withSpeakers.track.cues[0].text)
        val without = SrtFormat.parse(text, Locales.ES)
        assertNull(without.track.cues[0].speaker)
        val serialized = SrtFormat.serialize(withSpeakers.track, includeSpeakers = true)
        assertTrue(serialized.contains("ANA: Hola a todos"))
    }

    @Test
    fun `detection`() {
        assertTrue(SrtFormat.looksLikeSrt(sample))
        assertFalse(SrtFormat.looksLikeSrt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"))
    }
}

class WebVttFormatTest {
    private val sample =
        """
        WEBVTT - Mi video

        NOTE
        Comentario del autor

        STYLE
        ::cue { color: white; }

        REGION
        id:bottom
        width:80%

        cue-1
        00:00:01.000 --> 00:00:03.500 align:center position:50%
        <v Ana>Hola mundo</v>

        00:00:04.000 --> 00:00:06.000
        Segunda <i>línea</i>

        """.trimIndent()

    @Test
    fun `parses blocks settings and voices`() {
        val file = WebVttFormat.parse(sample, Locales.ES_AR)
        assertEquals("Mi video", file.headerComment)
        assertEquals(1, file.notes.size)
        assertEquals(1, file.styles.size)
        assertEquals(1, file.regions.size)
        assertEquals("bottom", file.regions[0].id)
        assertEquals(2, file.track.size)
        val first = file.track.cues[0]
        assertEquals("cue-1", first.identifier)
        assertEquals("Ana", first.speaker)
        assertEquals("Hola mundo", first.text)
        assertEquals("center", first.settings["align"])
        assertEquals("50%", first.settings["position"])
        assertTrue(file.diagnostics.isEmpty(), file.diagnostics.toString())
    }

    @Test
    fun `round trip preserves structure`() {
        val file = WebVttFormat.parse(sample, Locales.ES_AR)
        val serialized = WebVttFormat.serialize(file)
        assertTrue(serialized.startsWith("WEBVTT - Mi video"))
        assertTrue(serialized.contains("<v Ana>Hola mundo</v>"))
        assertTrue(serialized.contains("STYLE"))
        assertTrue(serialized.contains("REGION"))
        val reparsed = WebVttFormat.parse(serialized, Locales.ES_AR)
        assertEquals(file.track.cues, reparsed.track.cues)
    }

    @Test
    fun `missing signature is a diagnostic not a failure`() {
        val file =
            WebVttFormat.parse(
                "00:00:01.000 --> 00:00:02.000\nHola\n",
                Locales.ES,
            )
        assertEquals(1, file.track.size)
        assertTrue(file.diagnostics.any { it.code == "missing-signature" })
    }

    @Test
    fun `cue settings typed accessors`() {
        val settings = VttCueSettings.parse("align:end position:90%,center size:40% line:5%")
        assertEquals("end", settings.align)
        assertEquals(90.0, settings.positionPercent)
        assertEquals(40.0, settings.sizePercent)
        assertEquals("5%", settings.line)
        assertNull(settings.vertical)
        assertTrue(settings.serialize().contains("align:end"))
    }

    @Test
    fun `karaoke segments and payload`() {
        val cue =
            SubtitleCue(
                1000,
                3000,
                "Hola <00:00:01.500>mundo <00:00:02.000>cruel",
            )
        val segments = WebVttFormat.karaokeSegments(cue)
        assertEquals(3, segments.size)
        assertEquals(1000, segments[0].first)
        assertEquals(1500, segments[1].first)
        assertTrue(segments[1].second.contains("mundo"))
        val payload =
            WebVttFormat.karaokePayload(
                SubtitleCue(1000, 3000, "Hola mundo cruel"),
                listOf(1000, 1500, 2000),
            )
        assertEquals("Hola <00:00:01.500> mundo <00:00:02.000> cruel", payload)
    }

    @Test
    fun `conversions between formats`() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHola\n"
        val vtt = SubtitleConvert.srtToVtt(srt, Locales.ES)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:02.000"))
        val back = SubtitleConvert.vttToSrt(vtt, Locales.ES)
        assertTrue(back.contains("00:00:01,000 --> 00:00:02,000"))
        assertEquals(1, SubtitleConvert.parseAny(srt, Locales.ES)?.track?.size)
        assertEquals(1, SubtitleConvert.parseAny(vtt, Locales.ES)?.track?.size)
        assertNull(SubtitleConvert.parseAny("texto suelto", Locales.ES))
    }
}

class AssFormatTest {
    private fun track() =
        SubtitleTrack(
            Locales.ES_AR,
            listOf(
                SubtitleCue(1000, 3500, "Hola <i>mundo</i>", "Ana"),
                SubtitleCue(4000, 6000, "Segunda\nlínea"),
            ),
            title = "Mi video",
        )

    @Test
    fun `serializes script styles and events`() {
        val ass = AssFormat.serialize(track())
        assertTrue(ass.contains("[Script Info]"))
        assertTrue(ass.contains("Title: Mi video"))
        assertTrue(ass.contains("PlayResX: 1920"))
        assertTrue(ass.contains("[V4+ Styles]"))
        assertTrue(ass.contains("Style: Broadcast"))
        assertTrue(ass.contains("Dialogue: 0,0:00:01.00,0:00:03.50,Broadcast,Ana"))
        assertTrue(ass.contains("{\\i1}mundo{\\i0}"))
        assertTrue(ass.contains("Segunda\\Nlínea"))
    }

    @Test
    fun `parses back`() {
        val ass = AssFormat.serialize(track())
        val parsed = AssFormat.parse(ass, Locales.ES_AR)
        assertEquals(2, parsed.track.size)
        assertEquals(listOf("Broadcast"), parsed.styleNames)
        assertEquals(1920, parsed.playResX)
        assertEquals("Mi video", parsed.title)
        assertEquals("Ana", parsed.track.cues[0].speaker)
        assertEquals("Hola mundo", parsed.track.cues[0].text)
        assertEquals("Segunda\nlínea", parsed.track.cues[1].text)
        assertEquals(1000, parsed.track.cues[0].startMs)
    }

    @Test
    fun `karaoke export`() {
        val ass = AssFormat.serialize(track(), karaoke = true)
        assertTrue(ass.contains("{\\k"))
    }

    @Test
    fun `format registry and file names`() {
        assertEquals(SubtitleFileFormat.SRT, SubtitleFileFormat.fromFileName("v.es.srt"))
        assertEquals(SubtitleFileFormat.ASS, SubtitleFileFormat.fromFileName("v.ssa"))
        assertNull(SubtitleFileFormat.fromFileName("v.mp4"))
        assertEquals(
            SubtitleFileFormat.WEBVTT,
            SubtitleFileFormat.detect("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"),
        )
        val track = SubtitleTrack(Locales.ES_AR, emptyList(), forced = true, sdh = true)
        assertEquals(
            "video.es-AR.forced.sdh.vtt",
            SubtitleIo.fileName("video", track, SubtitleFileFormat.WEBVTT),
        )
        val parsed = SubtitleIo.parseFileName("video.es-AR.forced.sdh.vtt")
        assertEquals(Locales.ES_AR, parsed?.first)
        assertEquals(true, parsed?.second)
        assertEquals(true, parsed?.third)
        assertNull(SubtitleIo.parseFileName("video.mp4"))
    }

    @Test
    fun `io round trip per format`() {
        val track = track()
        for (format in SubtitleFileFormat.entries) {
            val text = SubtitleIo.serialize(track, format)
            val parsed = SubtitleIo.parse(text, Locales.ES_AR, format)
            assertEquals(2, parsed?.track?.size, "format $format")
        }
    }
}
