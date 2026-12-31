package com.rotalex.videostudio.core.engine.encode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CodecPresetsGeneratedTest {
    @Test fun x264_ultrafast() {
        assertEquals("ultrafast", X264Presets.ULTRAFAST.name)
        assertEquals(0.18, X264Presets.ULTRAFAST.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.ULTRAFAST, X264Presets.byName("ultrafast"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.ULTRAFAST, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("ultrafast"))
        assertTrue(profile.fingerprint.contains("ultrafast"))
    }

    @Test fun x264_superfast() {
        assertEquals("superfast", X264Presets.SUPERFAST.name)
        assertEquals(0.28, X264Presets.SUPERFAST.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.SUPERFAST, X264Presets.byName("superfast"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.SUPERFAST, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("superfast"))
        assertTrue(profile.fingerprint.contains("superfast"))
    }

    @Test fun x264_veryfast() {
        assertEquals("veryfast", X264Presets.VERYFAST.name)
        assertEquals(0.42, X264Presets.VERYFAST.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.VERYFAST, X264Presets.byName("veryfast"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.VERYFAST, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("veryfast"))
        assertTrue(profile.fingerprint.contains("veryfast"))
    }

    @Test fun x264_faster() {
        assertEquals("faster", X264Presets.FASTER.name)
        assertEquals(0.55, X264Presets.FASTER.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.FASTER, X264Presets.byName("faster"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.FASTER, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("faster"))
        assertTrue(profile.fingerprint.contains("faster"))
    }

    @Test fun x264_fast() {
        assertEquals("fast", X264Presets.FAST.name)
        assertEquals(0.7, X264Presets.FAST.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.FAST, X264Presets.byName("fast"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.FAST, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("fast"))
        assertTrue(profile.fingerprint.contains("fast"))
    }

    @Test fun x264_medium() {
        assertEquals("medium", X264Presets.MEDIUM.name)
        assertEquals(1.0, X264Presets.MEDIUM.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.MEDIUM, X264Presets.byName("medium"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.MEDIUM, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("medium"))
        assertTrue(profile.fingerprint.contains("medium"))
    }

    @Test fun x264_slow() {
        assertEquals("slow", X264Presets.SLOW.name)
        assertEquals(1.9, X264Presets.SLOW.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.SLOW, X264Presets.byName("slow"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.SLOW, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("slow"))
        assertTrue(profile.fingerprint.contains("slow"))
    }

    @Test fun x264_slower() {
        assertEquals("slower", X264Presets.SLOWER.name)
        assertEquals(3.2, X264Presets.SLOWER.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.SLOWER, X264Presets.byName("slower"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.SLOWER, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("slower"))
        assertTrue(profile.fingerprint.contains("slower"))
    }

    @Test fun x264_veryslow() {
        assertEquals("veryslow", X264Presets.VERYSLOW.name)
        assertEquals(5.5, X264Presets.VERYSLOW.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.VERYSLOW, X264Presets.byName("veryslow"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.VERYSLOW, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("veryslow"))
        assertTrue(profile.fingerprint.contains("veryslow"))
    }

    @Test fun x264_placebo() {
        assertEquals("placebo", X264Presets.PLACEBO.name)
        assertEquals(11.0, X264Presets.PLACEBO.relativeTimeFactor, 1e-9)
        assertEquals(X264Presets.PLACEBO, X264Presets.byName("placebo"))
        val profile = EncodeProfile(VideoCodec.H264_X264, X264Presets.PLACEBO, null, RateControl.Crf(20), 60, 3)
        assertTrue(profile.ffmpegArguments().contains("placebo"))
        assertTrue(profile.fingerprint.contains("placebo"))
    }

    @Test fun svtPreset0() {
        val preset = SvtAv1Preset(0)
        assertEquals(0, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("0"))
    }

    @Test fun svtPreset1() {
        val preset = SvtAv1Preset(1)
        assertEquals(1, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("1"))
    }

    @Test fun svtPreset2() {
        val preset = SvtAv1Preset(2)
        assertEquals(2, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("2"))
    }

    @Test fun svtPreset3() {
        val preset = SvtAv1Preset(3)
        assertEquals(3, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("3"))
    }

    @Test fun svtPreset4() {
        val preset = SvtAv1Preset(4)
        assertEquals(4, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("4"))
    }

    @Test fun svtPreset5() {
        val preset = SvtAv1Preset(5)
        assertEquals(5, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("5"))
    }

    @Test fun svtPreset6() {
        val preset = SvtAv1Preset(6)
        assertEquals(6, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("6"))
    }

    @Test fun svtPreset7() {
        val preset = SvtAv1Preset(7)
        assertEquals(7, preset.value)
        assertEquals(false, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("7"))
    }

    @Test fun svtPreset8() {
        val preset = SvtAv1Preset(8)
        assertEquals(8, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("8"))
    }

    @Test fun svtPreset9() {
        val preset = SvtAv1Preset(9)
        assertEquals(9, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("9"))
    }

    @Test fun svtPreset10() {
        val preset = SvtAv1Preset(10)
        assertEquals(10, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("10"))
    }

    @Test fun svtPreset11() {
        val preset = SvtAv1Preset(11)
        assertEquals(11, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("11"))
    }

    @Test fun svtPreset12() {
        val preset = SvtAv1Preset(12)
        assertEquals(12, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("12"))
    }

    @Test fun svtPreset13() {
        val preset = SvtAv1Preset(13)
        assertEquals(13, preset.value)
        assertEquals(true, preset.isFast)
        assertTrue(preset.relativeTimeFactor > 0.0)
        val profile = EncodeProfile(VideoCodec.AV1_SVT, null, preset, RateControl.Crf(30), 60, 0)
        assertTrue(profile.ffmpegArguments().contains("13"))
    }

    @Test fun presetCatalogOrdering() {
        val factors = X264Presets.ALL.map { it.relativeTimeFactor }
        assertEquals(factors.sorted(), factors)
        assertNull(X264Presets.byName("ludicrous"))
        assertThrows(IllegalArgumentException::class.java) { SvtAv1Preset(14) }
        assertThrows(IllegalArgumentException::class.java) { SvtAv1Preset(-1) }
    }

    @Test fun rateControlIdentities() {
        assertEquals("crf:18", RateControl.Crf(18).identity)
        assertEquals("lossless", RateControl.Lossless.identity)
        assertTrue(RateControl.Bitrate(1000L, 1500L, 2000L).identity.startsWith("br:1000"))
        assertThrows(IllegalArgumentException::class.java) { RateControl.Crf(64) }
        assertThrows(IllegalArgumentException::class.java) { RateControl.Bitrate(2000L, 1000L, 2000L) }
    }

    @Test fun twoPassHardLimit() {
        val base = EncodeProfile(VideoCodec.H264_X264, X264Presets.MEDIUM, null, RateControl.Crf(18), 60, 3)
        val constraint = SizeConstraint(16_000_000L, 60.0, 160_000L, hardLimit = true)
        val plan = TwoPassPlanner.plan(base, constraint, crfEstimatedFileBytes = 50_000_000L)
        assertEquals(SizeStrategy.TWO_PASS_BITRATE, plan.strategy)
        assertTrue(plan.targetVideoBitsPerSecond > 0L)
        assertTrue(plan.firstPassArguments("in.mp4").contains("-pass"))
        assertTrue(plan.secondPassArguments("in.mp4", "out.mp4").contains("out.mp4"))
        assertTrue(constraint.videoByteBudget < constraint.maxFileBytes)
    }

    @Test fun twoPassSoftLimitStrategies() {
        val base = EncodeProfile(VideoCodec.H264_X264, X264Presets.MEDIUM, null, RateControl.Crf(18), 60, 3)
        val constraint = SizeConstraint(16_000_000L, 60.0, 160_000L, hardLimit = false)
        assertEquals(
            SizeStrategy.CRF_ONLY,
            TwoPassPlanner.plan(base, constraint, 10_000_000L).strategy,
        )
        assertEquals(
            SizeStrategy.CRF_WITH_VBV_CAP,
            TwoPassPlanner.plan(base, constraint, 50_000_000L).strategy,
        )
        assertTrue(TwoPassPlanner.maxDurationSeconds(16_000_000L, 2_000_000L, 160_000L) > 50.0)
    }
}
