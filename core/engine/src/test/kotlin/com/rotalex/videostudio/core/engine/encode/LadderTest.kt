package com.rotalex.videostudio.core.engine.encode
import com.rotalex.videostudio.core.engine.segments.FrameRate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LadderTest {
    private fun source(): LadderSource = LadderSource(1080, 1920, FrameRate.FPS_30, 900L)

    @Test fun ladderShape() {
        val ladder = EncodeLadder.build(source())
        assertEquals(4, ladder.size)
        assertEquals(
            listOf(LadderRung.PROXY, LadderRung.DRAFT, LadderRung.FINAL, LadderRung.MASTER),
            ladder.map { it.rung },
        )
        assertTrue(EncodeLadder.validate(ladder).isEmpty())
        assertTrue(ladder.all { it.profile.gopSize == 60 })
        assertEquals(270, ladder[0].width)
        assertEquals(540, ladder[1].width)
        assertEquals(1080, ladder[2].width)
        assertEquals(1080, ladder[3].width)
    }

    @Test fun ladderQualityMonotonic() {
        val ladder = EncodeLadder.build(source())
        val crfs = ladder.map { (it.profile.rateControl as RateControl.Crf).value }
        assertEquals(crfs.sortedDescending(), crfs)
        assertTrue(ladder[3].profile.relativeTimeFactor > ladder[0].profile.relativeTimeFactor)
    }

    @Test fun cheapestRungAtLeastWidth() {
        val ladder = EncodeLadder.build(source())
        assertEquals(LadderRung.PROXY, EncodeLadder.cheapestRungAtLeastWidth(ladder, 200).rung)
        assertEquals(LadderRung.FINAL, EncodeLadder.cheapestRungAtLeastWidth(ladder, 1000).rung)
        assertEquals(LadderRung.MASTER, EncodeLadder.cheapestRungAtLeastWidth(ladder, 4000).rung)
    }

    @Test fun profileArgumentsCarryGopPolicy() {
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.MEDIUM, null, RateControl.Crf(18), 60, 3)
        val args = profile.ffmpegArguments()
        assertTrue(args.containsAll(listOf("-g", "60", "-sc_threshold", "0", "-crf", "18")))
        assertTrue(profile.fingerprint.contains("crf:18"))
    }

    @Test fun svtProfileArguments() {
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, SvtAv1Preset.FINAL, RateControl.Crf(30), 60, 0)
        val args = profile.ffmpegArguments()
        assertTrue(args.contains("libsvtav1"))
        assertTrue(args.contains("6"))
        assertTrue(SvtAv1Preset(13).relativeTimeFactor < SvtAv1Preset(4).relativeTimeFactor)
    }

    @Test fun estimationOrdering() {
        val ladder = EncodeLadder.build(source())
        val estimates = LadderEstimation.estimateLadder(source(), ladder)
        assertTrue(estimates[0].totalBytes < estimates[2].totalBytes)
        assertTrue(estimates[0].estimatedEncodeSeconds < estimates[3].estimatedEncodeSeconds)
        assertTrue(estimates.all { it.sizeLowBytes < it.totalBytes && it.totalBytes < it.sizeHighBytes })
    }

    @Test fun bitsPerPixelHalvingModel() {
        val at18 = LadderEstimation.bitsPerPixelForCrf(18)
        val at24 = LadderEstimation.bitsPerPixelForCrf(24)
        assertEquals(at18 / 2.0, at24, 1e-9)
        assertTrue(LadderEstimation.codecEfficiency(VideoCodec.AV1_SVT) < 1.0)
    }

    @Test fun plannerRecommendation() {
        val generous = LadderPlanner.plan(source(), secondBudget = 100000.0)
        assertEquals(LadderRung.FINAL, generous.recommended)
        val master = LadderPlanner.plan(source(), secondBudget = 100000.0, wantMaster = true)
        assertEquals(LadderRung.MASTER, master.recommended)
        val tight = LadderPlanner.plan(source(), secondBudget = 0.001)
        assertEquals(LadderRung.PROXY, tight.recommended)
        assertTrue(generous.problems.isEmpty())
    }

    @Test fun hardwareFingerprintStableAndBucketed() {
        val a =
            MachineDescription(
                "AMD Ryzen 7 5800X 8-Core Processor @ 3.80GHz",
                8,
                16,
                SimdLevel.AVX2,
                HardwareEncoder.NVENC,
                16L * 1073741824L,
                "Linux",
            )
        val b = a.copy(cpuModel = "amd ryzen 7 5800x 8-core processor", totalMemoryBytes = 15L * 1073741824L)
        assertEquals(HardwareFingerprint.fingerprint(a), HardwareFingerprint.fingerprint(b))
        assertEquals("medium/avx2/nvenc", HardwareFingerprint.label(a))
        assertTrue(HardwareFingerprint.calibrationCompatible(a, b))
        assertEquals(8, HardwareFingerprint.suggestedThreads(a, 1080, 1920))
    }

    @Test fun calibrationScaling() {
        val calibration = SpeedCalibration("hw", "profile", 1080, 1920, 60.0, 300L)
        assertEquals(15.0, calibration.secondsFor(900L), 1e-9)
        val smaller = calibration.scaledTo(540, 960)
        assertEquals(240.0, smaller.framesPerSecond, 1e-9)
    }

    @Test fun ffmpegPipeCommand() {
        val pipe = RawVideoPipePlan(1080, 1920, PixelFormats.YUV420P, FrameRate.FPS_30, 300L)
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.MEDIUM, null, RateControl.Crf(18), 60, 3)
        val command =
            FfmpegCommands.rawVideoPipeEncode(
                pipe,
                profile,
                ColorDescription.SRGB_FULL,
                AudioPlan.Aac(160000L),
                "audio.wav",
                "segment.mp4",
            )
        assertTrue(command.stdinIsRawVideo)
        assertEquals("ffmpeg", command.arguments.first())
        assertEquals("segment.mp4", command.arguments.last())
        assertTrue(command.arguments.contains("pipe:0"))
        assertTrue(command.arguments.contains("aac"))
        assertTrue(command.displayString().startsWith("ffmpeg "))
    }

    @Test fun ffmpegPngAndProbeCommands() {
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.FAST, null, RateControl.Crf(20), 60, 2)
        val command =
            FfmpegCommands.pngSequenceEncode(
                "frame-%05d.png",
                FrameRate.FPS_30,
                profile,
                ColorDescription.BT709_LIMITED,
                AudioPlan.None,
                null,
                "out.mp4",
            )
        assertFalse(command.stdinIsRawVideo)
        assertTrue(command.arguments.contains("-an"))
        assertTrue(FfmpegCommands.probeArguments("out.mp4").contains("ffprobe"))
        assertTrue(FfmpegCommands.firstPacketProbeArguments("out.mp4").contains("packet=flags,pts_time"))
    }

    @Test fun platformCompliance() {
        val preset = PlatformPresets.INSTAGRAM_REEL
        assertTrue(PresetCompliance.check(preset, 1080, 1920, 30.0, 60.0, 10_000_000L).isEmpty())
        val problems = PresetCompliance.check(preset, 720, 1280, 60.0, 600.0, 10_000_000L)
        assertEquals(3, problems.size)
        assertTrue(PlatformPresets.portrait().all { it.isPortrait })
        assertEquals(preset, PlatformPresets.byLabel("instagram reel"))
    }

    @Test fun qualityFloorsAndRegression() {
        val good = QualityMeasurement(40.0, 0.98, 93.0, 10_000_000L, 900L, 1080, 1920)
        assertTrue(QualityMetrics.floorFor(LadderRung.FINAL).accepts(good))
        val bad = good.copy(vmaf = 80.0)
        assertFalse(QualityMetrics.floorFor(LadderRung.FINAL).accepts(bad))
        assertEquals("ok", QualityMetrics.regressionVerdict(good, good))
        assertEquals("regression", QualityMetrics.regressionVerdict(good, bad))
        assertEquals(60.0, QualityMetrics.psnrFromMse(0.0), 1e-9)
        assertTrue(good.bitsPerPixel > 0.0)
    }
}
