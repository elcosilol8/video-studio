package com.rotalex.videostudio.core.engine.engine2.sync

import com.rotalex.videostudio.core.engine.engine2.cas.FrameRate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CaptionExportTest {
    private val cues =
        listOf(
            Cue(1, 0, 90, "Hola mundo"),
            Cue(2, 90, 180, "Segunda línea\ncon dos renglones"),
        )

    @Test
    fun webVttExportAndParse() {
        val vtt = CaptionExport.toWebVtt(cues, FrameRate.FPS_30)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:03.000"))
        assertTrue(vtt.contains("00:00:03.000 --> 00:00:06.000"))
        val parsed = CaptionExport.parseWebVtt(vtt)
        assertEquals(2, parsed.size)
        assertEquals(0L, parsed[0].startMillis)
        assertEquals(3000L, parsed[0].endMillis)
        assertEquals(listOf("Segunda línea", "con dos renglones"), parsed[1].lines)
    }

    @Test
    fun srtAndAssFormats() {
        val srt = CaptionExport.toSrt(cues, FrameRate.FPS_30)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:03,000"))
        assertTrue(srt.startsWith("1\n"))
        val ass = CaptionExport.toAss(cues, FrameRate.FPS_30)
        assertTrue(ass.contains("PlayResX: 1080"))
        assertTrue(ass.contains("Dialogue: 0,0:00:00.00,0:00:03.00,Default,Hola mundo"))
        assertTrue(ass.contains("Segunda línea\\Ncon dos renglones"))
    }

    @Test
    fun ntscTimingExact() {
        // 30000 frames at 30000/1001 = 1001 seconds exactly.
        val cue = listOf(Cue(1, 0, 30000, "fin"))
        val vtt = CaptionExport.toWebVtt(cue, FrameRate.NTSC_29_97)
        assertTrue(vtt.contains("00:16:41.000"), vtt)
    }
}
