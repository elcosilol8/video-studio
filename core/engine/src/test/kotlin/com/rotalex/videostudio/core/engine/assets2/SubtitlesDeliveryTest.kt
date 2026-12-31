package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubtitlesDeliveryTest {
    private val srt =
        """
        1
        00:00:01,000 --> 00:00:03,500
        Hola, bienvenidos

        2
        00:00:04,000 --> 00:00:06,000
        Hoy vemos el atardecer
        en la playa

        3
        00:00:07,250 --> 00:00:09,000
        Empecemos
        """.trimIndent()

    @Test
    fun `parse srt and export round trip`() {
        val result = SubtitleParser.parseSrt(srt, language = "es")
        assertTrue(result.isOk, "parse failed: ${result.errorOrNull()}")
        val track = result.getOrNull()!!
        assertEquals(3, track.cueCount)
        assertEquals(1000L, track.cues[0].startMs)
        assertEquals(3500L, track.cues[0].endMs)
        assertEquals(2500L, track.cues[0].durationMs)
        assertEquals(9000L, track.durationMs)
        assertEquals("Hola, bienvenidos", track.cueAt(2000)?.text)
        assertNull(track.cueAt(3600))
        val exported = track.toSrt()
        val reparsed = SubtitleParser.parseSrt(exported).getOrNull()!!
        assertEquals(track.cues.map { it.startMs }, reparsed.cues.map { it.startMs })
        assertEquals(track.cues.map { it.text }, reparsed.cues.map { it.text })
    }

    @Test
    fun `parse vtt with speaker and settings`() {
        val vtt =
            """
            WEBVTT - Mi video

            NOTE esto es un comentario

            cue-1
            00:00:01.000 --> 00:00:03.000 align:center
            <v Jessica>Hola a todos</v>

            00:00:04.000 --> 00:00:05.500
            Segunda linea
            """.trimIndent()
        val track = SubtitleParser.parseVtt(vtt, language = "es").getOrNull()!!
        assertEquals(2, track.cueCount)
        assertEquals("Jessica", track.cues[0].speaker)
        assertEquals("Hola a todos", track.cues[0].text)
        assertEquals("align:center", track.cues[0].settings)
        val exported = track.toVtt()
        assertTrue(exported.startsWith("WEBVTT"))
        assertTrue(exported.contains("<v Jessica>"))
        assertTrue(SubtitleParser.parseVtt("no header").isErr)
        assertTrue(SubtitleParser.parse(srt).isOk)
        assertTrue(SubtitleParser.parse(vtt).isOk)
        assertTrue(SubtitleParser.parseSrt("basura").isErr)
    }

    @Test
    fun `timestamp parse and format`() {
        assertEquals(3_661_500L, SubtitleTrack.parseTimestamp("01:01:01,500"))
        assertEquals(61_500L, SubtitleTrack.parseTimestamp("01:01.500"))
        assertNull(SubtitleTrack.parseTimestamp("99"))
        assertNull(SubtitleTrack.parseTimestamp("01:99.000"))
        assertEquals("01:01:01,500", SubtitleTrack.formatSrtTime(3_661_500))
        assertEquals("01:01:01.500", SubtitleTrack.formatVttTime(3_661_500))
    }

    @Test
    fun `cue metrics and track validation`() {
        val fast =
            SubtitleCue(
                1,
                0,
                1000,
                "Esta linea es demasiado larga para leerse en un segundo solamente",
            )
        assertTrue(fast.charsPerSecond() > 21)
        assertTrue(fast.wordsPerMinute() > 200)
        val track =
            SubtitleTrack(
                "es",
                listOf(
                    SubtitleCue(1, 0, 3000, "Primera linea"),
                    SubtitleCue(2, 2500, 5000, "Se solapa"),
                    fast.copy(index = 3, startMs = 6000, endMs = 7000),
                ),
            )
        val codes = track.validate().codes()
        assertTrue(codes.contains("subtitle.overlap"))
        assertTrue(codes.contains("subtitle.reading-speed"))
        val clean = SubtitleParser.parseSrt(srt).getOrNull()!!
        assertFalse(clean.validate().hasErrors)
        assertTrue(SubtitleTrack("es", emptyList()).validate().hasErrors)
    }

    @Test
    fun `shift drift frame rate and coverage`() {
        val track = SubtitleParser.parseSrt(srt).getOrNull()!!
        val shifted = track.shifted(1000)
        assertEquals(2000L, shifted.cues[0].startMs)
        val drift = track.driftCorrected(1000, 1100, 9000, 9900)
        assertEquals(1100L, drift.cues[0].startMs)
        assertTrue(drift.cues[2].startMs > track.cues[2].startMs)
        val converted = track.frameRateConverted(23.976, 25.0)
        assertTrue(converted.cues[2].startMs < track.cues[2].startMs)
        val coverage = track.coverageRatio(10_000)
        assertTrue(coverage in 0.5..0.8, "coverage $coverage")
        assertEquals(2, track.cuesInRange(TimeRangeMs(0, 5000)).size)
    }

    @Test
    fun `merge short gaps`() {
        val track =
            SubtitleTrack(
                "es",
                listOf(
                    SubtitleCue(1, 0, 1000, "Hola"),
                    SubtitleCue(2, 1100, 2000, "mundo"),
                    SubtitleCue(3, 5000, 6000, "Lejos"),
                ),
            )
        val merged = track.mergeShortGaps(gapMs = 200)
        assertEquals(2, merged.cueCount)
        assertEquals("Hola\nmundo", merged.cues[0].text)
        assertEquals(2000L, merged.cues[0].endMs)
    }

    private fun manifest(): DeliveryManifest {
        val ladder =
            LadderPlanner.ladder(
                Dimensions.FHD,
                Rational.FPS_30,
                VideoCodec.H264,
            )
        return DeliveryManifest(
            variants =
                ladder.mapIndexed { index, rung ->
                    DeliveryVariant(
                        uri = "v$index/playlist.m3u8",
                        rung = rung,
                        videoCodec = VideoCodec.H264,
                        audioCodec = AudioCodec.AAC,
                        audioGroupId = "audio",
                        subtitleGroupId = "subs",
                    )
                },
            audioRenditions =
                listOf(
                    AudioRendition(
                        uri = "audio/es/playlist.m3u8",
                        groupId = "audio",
                        name = "Espanol",
                        language = "es",
                        codec = AudioCodec.AAC,
                        bitrateBps = 128_000,
                        channels = 2,
                        isDefault = true,
                    ),
                ),
            subtitleRenditions =
                listOf(
                    SubtitleRendition(
                        uri = "subs/es.vtt",
                        groupId = "subs",
                        name = "Espanol",
                        language = "es",
                        isDefault = true,
                    ),
                ),
            durationMs = 120_000,
        )
    }

    @Test
    fun `hls master playlist content`() {
        val playlist = manifest().toHlsMasterPlaylist()
        assertTrue(playlist.startsWith("#EXTM3U"))
        assertTrue(playlist.contains("#EXT-X-MEDIA:TYPE=AUDIO"))
        assertTrue(playlist.contains("#EXT-X-MEDIA:TYPE=SUBTITLES"))
        assertTrue(playlist.contains("RESOLUTION=1920x1080"))
        assertTrue(playlist.contains("CODECS=\"avc1."))
        assertTrue(playlist.contains("mp4a.40.2"))
        assertTrue(playlist.contains("FRAME-RATE=30.000"))
        assertTrue(playlist.contains("AUDIO=\"audio\""))
        assertFalse(manifest().validate().hasErrors)
    }

    @Test
    fun `hls media playlist segments`() {
        val playlist = manifest().toHlsMediaPlaylist("seg-{index:05d}.ts")
        assertTrue(playlist.contains("#EXT-X-TARGETDURATION:6"))
        assertTrue(playlist.contains("#EXT-X-PLAYLIST-TYPE:VOD"))
        assertTrue(playlist.contains("seg-00000.ts"))
        assertTrue(playlist.contains("seg-00019.ts"))
        assertTrue(playlist.trimEnd().endsWith("#EXT-X-ENDLIST"))
        assertEquals(20, playlist.lines().count { it.startsWith("#EXTINF") })

        val live = manifest().copy(isLive = true, durationMs = 15_000)
        val livePlaylist = live.toHlsMediaPlaylist("s{index}.ts")
        assertTrue(livePlaylist.contains("EVENT"))
        assertFalse(livePlaylist.contains("#EXT-X-ENDLIST"))
        assertTrue(livePlaylist.contains("#EXTINF:3.000"))
    }

    @Test
    fun `dash mpd content and iso duration`() {
        val mpd = manifest().toDashMpd()
        assertTrue(mpd.contains("<MPD"))
        assertTrue(mpd.contains("mediaPresentationDuration=\"PT2M\""))
        assertTrue(mpd.contains("mimeType=\"video/mp4\""))
        assertTrue(mpd.contains("mimeType=\"audio/mp4\""))
        assertTrue(mpd.contains("mimeType=\"text/vtt\""))
        assertTrue(mpd.contains("width=\"1920\""))
        assertEquals("PT0S", DeliveryManifest.iso8601Duration(0))
        assertEquals("PT1H2M3.5S", DeliveryManifest.iso8601Duration(3_723_500))
        assertEquals("PT45S", DeliveryManifest.iso8601Duration(45_000))
    }

    @Test
    fun `manifest from transcode plan and codec strings`() {
        val source = Fixtures.asset()
        val plan = TranscodePlanner.plan(source, Fixtures.videoProbe()).getOrNull()!!
        val manifest = DeliveryManifest.fromPlan(plan, durationMs = 120_000, baseUri = "cdn/")
        assertTrue(manifest.variants.isNotEmpty())
        assertTrue(manifest.variants.all { it.uri.startsWith("cdn/") })
        val bitrates = manifest.variants.map { it.rung.totalBitrateBps }
        assertEquals(bitrates.sortedDescending(), bitrates)

        val hevc =
            DeliveryVariant(
                uri = "v/playlist.m3u8",
                rung = LadderRung(Dimensions.UHD_4K, 20_000_000, 128_000, Rational.FPS_60),
                videoCodec = VideoCodec.HEVC,
                audioCodec = AudioCodec.AAC,
            )
        assertTrue(hevc.videoCodecString().startsWith("hvc1."))
        val av1 = hevc.copy(videoCodec = VideoCodec.AV1)
        assertTrue(av1.videoCodecString().startsWith("av01."))
        val vp9 = hevc.copy(videoCodec = VideoCodec.VP9)
        assertTrue(vp9.videoCodecString().startsWith("vp09."))
        assertNotNull(hevc.codecsAttribute())
    }

    @Test
    fun `manifest validation catches broken groups`() {
        val broken =
            DeliveryManifest(
                variants =
                    listOf(
                        DeliveryVariant(
                            uri = "v/playlist.m3u8",
                            rung = LadderRung(Dimensions.HD, 1_000_000, 0, Rational.FPS_30),
                            videoCodec = VideoCodec.H264,
                            audioCodec = null,
                            audioGroupId = "missing-group",
                        ),
                    ),
                durationMs = 60_000,
            )
        assertTrue(broken.validate().codes().contains("manifest.audio.group"))
        assertTrue(
            DeliveryManifest(emptyList()).validate().codes().contains("manifest.empty"),
        )
    }
}
