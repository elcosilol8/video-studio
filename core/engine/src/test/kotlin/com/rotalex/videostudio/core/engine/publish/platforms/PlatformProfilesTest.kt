package com.rotalex.videostudio.core.engine.publish.platforms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlatformProfilesTest {
    @Test
    fun `every platform has a profile with sane limits`() {
        assertEquals(Platform.entries.size, PlatformProfiles.all.size)
        for (profile in PlatformProfiles.all) {
            assertTrue(profile.captionLimitGraphemes > 0, profile.platform.id)
            assertTrue(profile.maxDurationSeconds > profile.minDurationSeconds, profile.platform.id)
            assertTrue(profile.acceptedAspectRatios.isNotEmpty(), profile.platform.id)
            assertTrue(profile.hashtagRecommendedMax <= profile.hashtagLimit || profile.hashtagLimit == 0)
        }
    }

    @Test
    fun `known platform facts hold`() {
        val threads = PlatformProfiles.of(Platform.THREADS)
        assertEquals(500, threads.captionLimitGraphemes)
        assertEquals(SchedulingSupport.NONE, threads.schedulingSupport)
        val reels = PlatformProfiles.of(Platform.INSTAGRAM_REELS)
        assertTrue(reels.supportsFirstComment)
        assertTrue(reels.canScheduleNatively)
        assertEquals(Platform.INSTAGRAM_REELS, Platform.fromId("instagram_reels"))
        assertNull(Platform.fromId("myspace"))
    }

    @Test
    fun `aspect ratio parsing reduction and matching`() {
        assertEquals(AspectRatio(9, 16), AspectRatio.parse("1080x1920"))
        assertEquals(AspectRatio(16, 9), AspectRatio.parse("16:9"))
        assertNull(AspectRatio.parse("wide"))
        assertTrue(AspectRatio.VERTICAL_9_16.isVertical)
        assertTrue(AspectRatio.VERTICAL_9_16.matchesDimensions(1080, 1920))
        assertFalse(AspectRatio.VERTICAL_9_16.matchesDimensions(1920, 1080))
        assertEquals("9:16", AspectRatio(1080, 1920).toString())
    }

    @Test
    fun `scheduling window arithmetic`() {
        val reels = PlatformProfiles.of(Platform.INSTAGRAM_REELS)
        val now = 1_000_000L
        assertEquals(now + 600, reels.earliestSchedulableEpoch(now))
        assertEquals(now + 75L * 86400, reels.latestSchedulableEpoch(now))
        val threads = PlatformProfiles.of(Platform.THREADS)
        assertEquals(Long.MAX_VALUE, threads.latestSchedulableEpoch(now))
    }

    @Test
    fun `caption fit uses graphemes not utf16 units`() {
        val threads = PlatformProfiles.of(Platform.THREADS)
        val emojiCaption = "👍🏽".repeat(500)
        assertTrue(threads.captionFits(emojiCaption))
        assertFalse(threads.captionFits(emojiCaption + "a"))
        assertEquals(0, threads.captionRemaining(emojiCaption))
    }

    private fun goodSpec() =
        MediaSpec(
            pixelWidth = 1080,
            pixelHeight = 1920,
            durationSeconds = 45.0,
            fileSizeBytes = 20_000_000,
            videoCodec = "h264",
            audioCodec = "aac",
            frameRate = 30.0,
            hasAudioTrack = true,
            loudnessLufs = -14.0,
        )

    @Test
    fun `good media passes the reels gate`() {
        val result = MediaValidator.validate(goodSpec(), PlatformProfiles.of(Platform.INSTAGRAM_REELS))
        assertTrue(result.isPublishable, result.issues.toString())
        assertTrue(result.warnings.isEmpty(), result.warnings.toString())
    }

    @Test
    fun `loudness outside the factory gate blocks`() {
        val quiet = goodSpec().copy(loudnessLufs = -20.0)
        val result = MediaValidator.validate(quiet, PlatformProfiles.of(Platform.TIKTOK))
        assertFalse(result.isPublishable)
        assertTrue(result.blockers.any { it.code == "media.loudness" })
        val unmeasured = goodSpec().copy(loudnessLufs = null)
        val warningOnly = MediaValidator.validate(unmeasured, PlatformProfiles.of(Platform.TIKTOK))
        assertTrue(warningOnly.isPublishable)
        assertTrue(warningOnly.warnings.any { it.code == "media.loudness.unknown" })
    }

    @Test
    fun `duration aspect and codec blockers`() {
        val shorts = PlatformProfiles.of(Platform.YOUTUBE_SHORTS)
        val tooLong = MediaValidator.validate(goodSpec().copy(durationSeconds = 300.0), shorts)
        assertTrue(tooLong.blockers.any { it.code == "media.duration.long" })
        val horizontal =
            MediaValidator.validate(
                goodSpec().copy(pixelWidth = 1920, pixelHeight = 1080),
                PlatformProfiles.of(Platform.WHATSAPP_STATUS),
            )
        assertTrue(horizontal.blockers.any { it.code == "media.aspect" })
        val codec =
            MediaValidator.validate(
                goodSpec().copy(videoCodec = "wmv3"),
                PlatformProfiles.of(Platform.TIKTOK),
            )
        assertTrue(codec.blockers.any { it.code == "media.codec.video" })
    }

    @Test
    fun `fitting queries filter correctly`() {
        val vertical = PlatformProfiles.fittingMedia(AspectRatio.VERTICAL_9_16, 45.0)
        assertTrue(vertical.any { it.platform == Platform.INSTAGRAM_REELS })
        assertFalse(vertical.any { it.platform == Platform.YOUTUBE_VIDEO && it.acceptedAspectRatios.none { r -> r.isVertical } })
        val shortCaption = PlatformProfiles.fittingCaption("hola")
        assertEquals(Platform.entries.size, shortCaption.size)
        val longCaption = PlatformProfiles.fittingCaption("a".repeat(3000))
        assertTrue(longCaption.all { it.captionLimitGraphemes >= 3000 })
    }
}
