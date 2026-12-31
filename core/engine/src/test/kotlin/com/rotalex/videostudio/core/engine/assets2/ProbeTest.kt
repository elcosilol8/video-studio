package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ProbeTest {
    @Test
    fun `probe derived values`() {
        val probe = Fixtures.videoProbe()
        assertEquals(MediaKind.VIDEO, probe.inferredKind())
        assertEquals(Dimensions.FHD, probe.dimensions())
        assertEquals(8_128_000L, probe.summedStreamBitrateBps())
        assertEquals(0.0, probe.containerOverheadRatio()!!, 0.001)
        assertEquals(121_920_000L, probe.expectedSizeBytes())
        assertNotNull(probe.primaryVideo)
        assertNotNull(probe.primaryAudio)
        assertTrue(probe.validate().issues.none { it.isBlocking })
    }

    @Test
    fun `video stream display dimensions with rotation and sar`() {
        val rotated =
            VideoStream(
                index = 0,
                codec = "h264",
                dimensions = Dimensions.FHD,
                frameRate = Rational.FPS_30,
                rotationDegrees = 90,
            )
        assertEquals(Dimensions(1080, 1920), rotated.displayDimensions())
        val anamorphic =
            VideoStream(
                index = 0,
                codec = "h264",
                dimensions = Dimensions(1440, 1080),
                frameRate = Rational.FPS_25,
                sampleAspectRatio = Rational.of(4, 3),
            )
        assertEquals(Dimensions(1920, 1080), anamorphic.displayDimensions())
        val hdr =
            VideoStream(
                index = 0,
                codec = "hevc",
                dimensions = Dimensions.UHD_4K,
                frameRate = Rational.FPS_60,
                transfer = TransferFunction.PQ,
                bitDepth = 10,
                bitrateBps = 25_000_000,
            )
        assertTrue(hdr.isHdr)
        assertTrue(hdr.bitsPerPixelPerFrame()!! > 0.04)
        assertEquals(3600L, hdr.estimatedFrameCount(60_000))
    }

    @Test
    fun `audio stream helpers`() {
        val audio =
            AudioStream(
                index = 0,
                codec = "flac",
                sampleRateHz = 48000,
                channels = 2,
                bitDepth = 16,
                integratedLoudnessLufs = -20.0,
                truePeakDbtp = -0.5,
            )
        assertTrue(audio.isLossless)
        assertEquals(1_536_000L, audio.pcmBitrateBps())
        assertEquals(6.0, audio.gainToTargetLufs(-14.0)!!, 0.001)
        assertFalse(audio.peakSafe(1.0)!!)
        assertTrue(audio.peakSafe(0.4)!!)
        val layout = AudioChannelLayout.parse("5.1")
        assertEquals(6, layout.channels)
        assertEquals(AudioChannelLayout.STEREO, AudioChannelLayout.fromChannels(2))
        assertEquals(AudioChannelLayout.UNKNOWN, AudioChannelLayout.fromChannels(5))
    }

    @Test
    fun `probe validation catches problems`() {
        val odd =
            MediaProbe(
                containerFormat = "mp4",
                durationMs = 1000,
                sizeBytes = 1000,
                streams =
                    listOf(
                        VideoStream(
                            index = 0,
                            codec = "h264",
                            dimensions = Dimensions(1919, 1079),
                            frameRate = Rational.of(0, 1),
                        ),
                    ),
            )
        val codes = odd.validate().codes()
        assertTrue(codes.contains("probe.video.odd-dimensions"))
        assertTrue(codes.contains("probe.video.fps"))

        val empty = MediaProbe(containerFormat = "", durationMs = null, sizeBytes = 0)
        assertTrue(empty.validate().codes().contains("probe.empty"))

        val duplicateIndex =
            MediaProbe(
                containerFormat = "mp4",
                durationMs = 1000,
                sizeBytes = 100,
                streams =
                    listOf(
                        AudioStream(0, "aac", 48000, 2),
                        AudioStream(0, "aac", 48000, 2),
                    ),
            )
        assertTrue(duplicateIndex.validate().codes().contains("probe.index.duplicate"))

        val weirdAudio =
            MediaProbe(
                containerFormat = "wav",
                durationMs = 1000,
                sizeBytes = 100,
                streams =
                    listOf(
                        AudioStream(
                            0,
                            "pcm_s16le",
                            12345,
                            2,
                            integratedLoudnessLufs = 3.0,
                            truePeakDbtp = 1.2,
                        ),
                    ),
            )
        val audioCodes = weirdAudio.validate().codes()
        assertTrue(audioCodes.contains("probe.audio.rate"))
        assertTrue(audioCodes.contains("probe.audio.loudness"))
        assertTrue(audioCodes.contains("probe.audio.peak"))
    }

    @Test
    fun `image and font info`() {
        val image =
            ImageInfo(
                dimensions = Dimensions(4000, 3000),
                format = "jpeg",
                orientationExif = 6,
                dpi = 300,
            )
        assertEquals(Dimensions(3000, 4000), image.displayDimensions())
        val (widthInches, _) = image.printSizeInches()
        assertTrue(abs(widthInches - 13.33) < 0.01)

        val font = FontInfo(familyName = "Inter", weight = 700, isItalic = true)
        assertTrue(font.isBold)
        assertEquals("Bold", font.weightLabel())
        assertEquals("Regular", FontInfo("Inter", weight = 400).weightLabel())
        assertEquals("Black", FontInfo("Inter", weight = 900).weightLabel())
    }

    @Test
    fun `ffprobe json parsing`() {
        val json =
            """
            {
              "streams": [
                {
                  "index": 0, "codec_name": "h264", "codec_type": "video",
                  "profile": "High", "width": 1920, "height": 1080,
                  "coded_width": 1920, "coded_height": 1088,
                  "r_frame_rate": "30000/1001", "avg_frame_rate": "30000/1001",
                  "pix_fmt": "yuv420p", "color_space": "bt709",
                  "color_transfer": "bt709", "field_order": "progressive",
                  "bit_rate": "8000000", "nb_frames": "3600",
                  "sample_aspect_ratio": "1:1",
                  "disposition": {"default": 1, "attached_pic": 0},
                  "tags": {"language": "und"}
                },
                {
                  "index": 1, "codec_name": "aac", "codec_type": "audio",
                  "sample_rate": "48000", "channels": 2,
                  "channel_layout": "stereo", "bit_rate": "128000",
                  "disposition": {"default": 1},
                  "tags": {"language": "spa", "title": "Espanol"}
                },
                {
                  "index": 2, "codec_name": "subrip", "codec_type": "subtitle",
                  "disposition": {"default": 0, "forced": 1},
                  "tags": {"language": "eng"}
                }
              ],
              "format": {
                "format_name": "mov,mp4,m4a,3gp,3g2,mj2",
                "duration": "120.500000",
                "size": "122000000",
                "bit_rate": "8100000",
                "tags": {"title": "Mi video", "encoder": "Lavf60"}
              }
            }
            """.trimIndent()
        val result = FfprobeJsonParser.parse(json, probedAtMs = Fixtures.NOW)
        assertTrue(result.isOk, "parse failed: ${result.errorOrNull()}")
        val probe = result.getOrNull()!!
        assertEquals("mov", probe.containerFormat)
        assertEquals(120_500L, probe.durationMs)
        assertEquals(122_000_000L, probe.sizeBytes)
        assertEquals(3, probe.streams.size)
        val video = probe.primaryVideo!!
        assertEquals("h264", video.codec)
        assertEquals("29.97", video.frameRate.fpsLabel())
        assertEquals(ColorSpace.BT709, video.colorSpace)
        assertEquals(8, video.bitDepth)
        assertEquals(3600L, video.frameCount)
        val audio = probe.primaryAudio!!
        assertEquals(48000, audio.sampleRateHz)
        assertEquals("spa", audio.language)
        val subtitle = probe.subtitleStreams.single()
        assertTrue(subtitle.isForced)
        assertTrue(subtitle.isTextBased)
        assertEquals("Mi video", probe.tags["title"])
        assertEquals("ffprobe", probe.probedWith)
    }

    @Test
    fun `ffprobe parsing rotation hdr and errors`() {
        val json =
            """
            {"streams": [{
              "index": 0, "codec_name": "hevc", "codec_type": "video",
              "width": 3840, "height": 2160, "r_frame_rate": "60/1",
              "pix_fmt": "yuv420p10le", "color_space": "bt2020nc",
              "color_transfer": "smpte2084",
              "side_data_list": [{"rotation": -90}],
              "disposition": {"default": 1}
            }], "format": {"format_name": "mp4", "duration": "10.0", "size": "1000"}}
            """.trimIndent()
        val probe = FfprobeJsonParser.parse(json).getOrNull()!!
        val video = probe.primaryVideo!!
        assertEquals(270, video.rotationDegrees)
        assertTrue(video.isHdr)
        assertEquals(10, video.bitDepth)
        assertEquals(ColorSpace.BT2020, video.colorSpace)
        assertTrue(FfprobeJsonParser.parse("not json").isErr)
        assertTrue(FfprobeJsonParser.parse("[1,2]").isErr)
    }

    @Test
    fun `pixel and sample format helpers`() {
        assertEquals(10, FfprobeJsonParser.bitDepthFromPixelFormat("yuv420p10le"))
        assertEquals(12, FfprobeJsonParser.bitDepthFromPixelFormat("yuv422p12le"))
        assertEquals(8, FfprobeJsonParser.bitDepthFromPixelFormat("yuv420p"))
        assertEquals(16, FfprobeJsonParser.bitDepthFromSampleFormat("s16"))
        assertEquals(32, FfprobeJsonParser.bitDepthFromSampleFormat("fltp"))
        assertNull(FfprobeJsonParser.bitDepthFromSampleFormat("unknown"))
        assertEquals(TransferFunction.HLG, FfprobeJsonParser.transferFrom("arib-std-b67"))
        assertEquals(ColorSpace.UNKNOWN, FfprobeJsonParser.colorSpaceFrom(null))
    }

    @Test
    fun `probe diff`() {
        val before = Fixtures.videoProbe()
        val after =
            Fixtures.videoProbe(
                durationMs = 121_000,
                dimensions = Dimensions(1280, 720),
                codec = "hevc",
                fps = Rational.FPS_25,
            )
        val diff = ProbeComparison.diff(before, after)
        assertFalse(diff.isIdentical)
        assertEquals(1000L, diff.durationDeltaMs)
        assertTrue(diff.changedFields.any { it.contains("codec") })
        assertTrue(diff.changedFields.any { it.contains("dimensions") })
        assertTrue(diff.changedFields.any { it.contains("fps") })
        assertTrue(ProbeComparison.diff(before, before).isIdentical)
    }

    @Test
    fun `audio math`() {
        assertEquals(0.0, AudioMath.amplitudeToDb(1.0), 0.001)
        assertEquals(-6.02, AudioMath.amplitudeToDb(0.5), 0.01)
        assertEquals(0.5, AudioMath.dbToAmplitude(-6.02), 0.01)
        val sine =
            DoubleArray(4800) { i ->
                kotlin.math.sin(2 * Math.PI * 440 * i / 48000.0)
            }
        assertEquals(-3.01, AudioMath.rmsDbfs(sine), 0.05)
        assertEquals(0.0, AudioMath.peakDbfs(sine), 0.05)
        assertTrue(AudioMath.crestFactorDb(sine) > 2.9)
        assertEquals(48000L, AudioMath.samplesForDuration(1000, 48000))
        assertEquals(1000L, AudioMath.durationForSamples(48000, 48000))
    }
}
