package com.rotalex.videostudio.core.engine.assets2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VariantPlanTest {
    @Test
    fun `codec lookup and container compatibility`() {
        assertEquals(VideoCodec.H264, VideoCodec.fromId("libx264"))
        assertEquals(VideoCodec.HEVC, VideoCodec.fromId("h265"))
        assertNull(VideoCodec.fromId("unknown"))
        assertEquals(AudioCodec.OPUS, AudioCodec.fromId("libopus"))
        assertTrue(ContainerFormat.MP4.supportsVideo(VideoCodec.H264))
        assertFalse(ContainerFormat.MP4.supportsVideo(VideoCodec.VP9))
        assertTrue(ContainerFormat.WEBM.supportsVideo(VideoCodec.VP9))
        assertTrue(ContainerFormat.WEBM.supportsAudio(AudioCodec.OPUS))
        assertFalse(ContainerFormat.WEBM.supportsAudio(AudioCodec.AAC))
        assertTrue(ContainerFormat.MKV.supportsVideo(VideoCodec.PRORES))
        assertTrue(ContainerFormat.MP3.isAudioOnly)
        assertFalse(ContainerFormat.MP4.isAudioOnly)
    }

    @Test
    fun `bitrate model scales with codec efficiency`() {
        val dims = Dimensions.FHD
        val h264 = BitrateModel.videoBitrateBps(dims, 30.0, VideoCodec.H264)
        val hevc = BitrateModel.videoBitrateBps(dims, 30.0, VideoCodec.HEVC)
        val av1 = BitrateModel.videoBitrateBps(dims, 30.0, VideoCodec.AV1)
        assertTrue(h264 > hevc)
        assertTrue(hevc > av1)
        // 1080p30 H.264 medium quality lands in a sane range.
        assertTrue(h264 in 4_000_000..8_000_000, "h264 bitrate $h264")
        val highMotion =
            BitrateModel.videoBitrateBps(
                dims,
                30.0,
                VideoCodec.H264,
                motionComplexity = 1.5,
            )
        assertTrue(highMotion > h264)
        assertEquals(
            112_000L,
            BitrateModel.audioBitrateBps(AudioCodec.AAC, 2),
        )
        assertTrue(
            BitrateModel.audioBitrateBps(AudioCodec.FLAC, 2) > 500_000,
        )
        assertTrue(
            BitrateModel.imageBytes(dims, ImageFormat.AVIF) <
                BitrateModel.imageBytes(dims, ImageFormat.JPEG),
        )
        assertTrue(
            BitrateModel.imageBytes(dims, ImageFormat.PNG) >
                BitrateModel.imageBytes(dims, ImageFormat.JPEG),
        )
    }

    @Test
    fun `ladder never upscales and decreases`() {
        val ladder =
            LadderPlanner.ladder(
                Dimensions.FHD,
                Rational.FPS_30,
                VideoCodec.H264,
            )
        assertEquals(1080, ladder.first().dimensions.height)
        assertTrue(ladder.all { it.dimensions.height <= 1080 })
        val bitrates = ladder.map { it.videoBitrateBps }
        assertEquals(bitrates.sortedDescending(), bitrates)
        assertTrue(ladder.all { it.dimensions.width % 2 == 0 })
        assertTrue(ladder.size >= 5)

        val small =
            LadderPlanner.ladder(
                Dimensions(640, 360),
                Rational.FPS_30,
                VideoCodec.H264,
            )
        assertEquals(360, small.first().dimensions.height)

        val tiny =
            LadderPlanner.ladder(
                Dimensions(160, 90),
                Rational.FPS_30,
                VideoCodec.H264,
            )
        assertEquals(1, tiny.size)
        assertEquals(Dimensions(160, 90), tiny.first().dimensions)
    }

    @Test
    fun `ladder respects device caps and vertical content`() {
        val vertical =
            LadderPlanner.ladder(
                Dimensions.VERTICAL_FHD,
                Rational.FPS_60,
                VideoCodec.H264,
                DeviceProfiles.VERTICAL_SOCIAL,
            )
        assertTrue(vertical.all { it.dimensions.width <= 1080 })
        assertTrue(vertical.all { it.dimensions.isPortrait })
        assertEquals(1920, vertical.first().dimensions.height)
        // Lower rungs halve 60fps.
        val lowRung = vertical.last()
        assertEquals(30.0, lowRung.frameRate.value, 0.01)

        val legacy =
            LadderPlanner.ladder(
                Dimensions.UHD_4K,
                Rational.FPS_60,
                VideoCodec.H264,
                DeviceProfiles.WEB_LEGACY,
            )
        assertTrue(legacy.all { it.dimensions.height <= 1080 })
        assertTrue(legacy.all { it.frameRate.value <= 30.0 })
        assertTrue(legacy.all { it.videoBitrateBps <= 12_000_000 })
    }

    @Test
    fun `rung selection by bandwidth`() {
        val ladder =
            LadderPlanner.ladder(
                Dimensions.FHD,
                Rational.FPS_30,
                VideoCodec.H264,
            )
        val rich = LadderPlanner.rungForBandwidth(ladder, 100_000_000)
        assertEquals(ladder.first(), rich)
        val poor = LadderPlanner.rungForBandwidth(ladder, 200_000)
        assertEquals(ladder.last(), poor)
        val mid = LadderPlanner.rungForBandwidth(ladder, 3_000_000)
        assertNotNull(mid)
        assertTrue(mid!!.totalBitrateBps <= 2_400_000)
    }

    @Test
    fun `transcode plan for video source`() {
        val source = Fixtures.asset()
        val probe = Fixtures.videoProbe(durationMs = 120_000)
        val result =
            TranscodePlanner.plan(
                source,
                probe,
                TranscodeOptions(
                    devices = listOf(DeviceProfiles.WEB_LEGACY, DeviceProfiles.MOBILE_IOS),
                    includeSprite = true,
                    includeAudioRendition = true,
                ),
            )
        assertTrue(result.isOk, "plan failed: ${result.errorOrNull()}")
        val plan = result.getOrNull()!!
        assertTrue(plan.variants.any { it.kind == VariantKind.TRANSCODE })
        assertTrue(plan.variants.any { it.kind == VariantKind.POSTER })
        assertTrue(plan.variants.any { it.kind == VariantKind.THUMBNAIL })
        assertTrue(plan.variants.any { it.kind == VariantKind.WAVEFORM })
        assertTrue(plan.variants.any { it.kind == VariantKind.SPRITE })
        assertTrue(plan.variants.any { it.kind == VariantKind.AUDIO_RENDITION })
        assertTrue(plan.totalEstimatedBytes > 0)
        assertTrue(plan.estimatedComputeSeconds > 0)
        assertFalse(plan.validate().hasErrors)
        // iOS prefers HEVC.
        val iosVariants = plan.variants.filter { it.deviceProfileId == "mobile-ios" }
        assertTrue(iosVariants.all { it.videoCodec == VideoCodec.HEVC })
        // File names are deterministic and carry the extension.
        val first = plan.variants.first { it.kind == VariantKind.TRANSCODE }
        assertTrue(first.fileName("Mi Video").endsWith(".mp4"))
        assertTrue(first.fileName("Mi Video").startsWith("mi-video-"))
    }

    @Test
    fun `transcode plan for audio and image`() {
        val audioSource =
            Fixtures.asset(
                name = "tema.mp3",
                kind = MediaKind.AUDIO,
                mime = "audio/mpeg",
                dimensions = null,
            )
        val audioPlan = TranscodePlanner.plan(audioSource, Fixtures.audioProbe())
        assertTrue(audioPlan.isOk)
        val audioVariants = audioPlan.getOrNull()!!.variants
        assertEquals(3, audioVariants.count { it.kind == VariantKind.AUDIO_RENDITION })
        assertTrue(audioVariants.any { it.kind == VariantKind.WAVEFORM })

        val imageSource =
            Fixtures.asset(
                name = "foto.jpg",
                kind = MediaKind.IMAGE,
                mime = "image/jpeg",
                durationMs = null,
                dimensions = Dimensions(4000, 3000),
            )
        val imagePlan = TranscodePlanner.plan(imageSource, Fixtures.imageProbe())
        assertTrue(imagePlan.isOk)
        val imageVariants = imagePlan.getOrNull()!!.variants
        assertTrue(imageVariants.all { it.kind == VariantKind.IMAGE_RESIZE })
        assertTrue(imageVariants.any { it.id == "webp-full" })

        val fontSource =
            Fixtures.asset(
                name = "inter.ttf",
                kind = MediaKind.FONT,
                mime = "font/ttf",
                durationMs = null,
                dimensions = null,
            )
        val fontProbe =
            MediaProbe(
                containerFormat = "ttf",
                durationMs = null,
                sizeBytes = 1000,
                font = FontInfo("Inter"),
            )
        assertTrue(TranscodePlanner.plan(fontSource, fontProbe).isErr)
    }

    @Test
    fun `budget drops low priority variants first`() {
        val source = Fixtures.asset()
        val probe = Fixtures.videoProbe(durationMs = 600_000)
        val full =
            TranscodePlanner
                .plan(
                    source,
                    probe,
                    TranscodeOptions(includeSprite = true),
                ).getOrNull()!!
        val budget = full.totalEstimatedBytes / 3
        val trimmed =
            TranscodePlanner
                .plan(
                    source,
                    probe,
                    TranscodeOptions(includeSprite = true, maxTotalBytes = budget),
                ).getOrNull()!!
        assertTrue(trimmed.totalEstimatedBytes < full.totalEstimatedBytes)
        assertFalse(trimmed.variants.any { it.kind == VariantKind.SPRITE })
        // Poster survives budget cuts.
        assertTrue(trimmed.variants.any { it.kind == VariantKind.POSTER })
    }

    @Test
    fun `poster timestamp and sprite frames`() {
        assertEquals(0L, TranscodePlanner.posterTimestampMs(0))
        assertEquals(12_000L, TranscodePlanner.posterTimestampMs(120_000))
        assertTrue(TranscodePlanner.posterTimestampMs(2000) in 500..1500)
        assertEquals(24, TranscodePlanner.spriteFrameCount(120_000))
        assertEquals(400, TranscodePlanner.spriteFrameCount(10_000_000))
        assertEquals(1, TranscodePlanner.spriteFrameCount(1000))
    }

    @Test
    fun `segment planner math`() {
        assertEquals(20, SegmentPlanner.segmentCount(120_000, 6000))
        assertEquals(21, SegmentPlanner.segmentCount(120_001, 6000))
        assertEquals(0, SegmentPlanner.segmentCount(0))
        assertEquals(180, SegmentPlanner.gopFrames(Rational.FPS_30, 6000))
        assertEquals(150, SegmentPlanner.gopFrames(Rational.FPS_25, 6000))
        val sizes = SegmentPlanner.segmentSizes(8_000_000, 15_000, 6000)
        assertEquals(3, sizes.size)
        assertEquals(6_000_000L, sizes[0])
        assertEquals(3_000_000L, sizes[2])
    }

    @Test
    fun `plan validation catches bad container pairing`() {
        val bad =
            TranscodePlan(
                sourceAssetId = AssetId("a1"),
                variants =
                    listOf(
                        PlannedVariant(
                            id = "v1",
                            kind = VariantKind.TRANSCODE,
                            role = AssetRole.TRANSCODE,
                            container = ContainerFormat.WEBM,
                            videoCodec = VideoCodec.H264,
                            audioCodec = AudioCodec.AAC,
                            imageFormat = null,
                            dimensions = Dimensions.HD,
                            frameRate = Rational.FPS_30,
                            videoBitrateBps = 1_000_000,
                            audioBitrateBps = 128_000,
                            estimatedBytes = 1000,
                        ),
                    ),
                totalEstimatedBytes = 1000,
                estimatedComputeSeconds = 1.0,
            )
        val report = bad.validate()
        assertTrue(report.codes().contains("plan.container.video"))
        assertTrue(report.codes().contains("plan.container.audio"))
    }

    @Test
    fun `device profile acceptance`() {
        val device = DeviceProfiles.WEB_LEGACY
        assertTrue(device.accepts(VideoCodec.H264, Dimensions.FHD, 30.0, 8_000_000))
        assertFalse(device.accepts(VideoCodec.VP9, Dimensions.FHD, 30.0, 8_000_000))
        assertFalse(device.accepts(VideoCodec.H264, Dimensions.UHD_4K, 30.0, 8_000_000))
        assertFalse(device.accepts(VideoCodec.H264, Dimensions.FHD, 60.0, 8_000_000))
        assertNotNull(DeviceProfiles.byId("tv-4k"))
        assertNull(DeviceProfiles.byId("nope"))
    }
}
