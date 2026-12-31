package com.rotalex.videostudio.core.engine.encode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class PlatformPresetsGeneratedTest {
    @Test fun platform_instagram_reel() {
        val preset = PlatformPresets.INSTAGRAM_REEL
        assertEquals("Instagram Reel", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1920, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("Instagram Reel"))
        val ok = PresetCompliance.check(preset, 1080, 1920, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_instagram_feed_4_5() {
        val preset = PlatformPresets.INSTAGRAM_FEED_4_5
        assertEquals("Instagram Feed 4:5", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1350, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("Instagram Feed 4:5"))
        val ok = PresetCompliance.check(preset, 1080, 1350, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_instagram_square() {
        val preset = PlatformPresets.INSTAGRAM_SQUARE
        assertEquals("Instagram Square", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1080, preset.height)
        assertEquals(false, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("Instagram Square"))
        val ok = PresetCompliance.check(preset, 1080, 1080, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_tiktok() {
        val preset = PlatformPresets.TIKTOK
        assertEquals("TikTok", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1920, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("TikTok"))
        val ok = PresetCompliance.check(preset, 1080, 1920, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_youtube_shorts() {
        val preset = PlatformPresets.YOUTUBE_SHORTS
        assertEquals("YouTube Shorts", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1920, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("YouTube Shorts"))
        val ok = PresetCompliance.check(preset, 1080, 1920, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_youtube_1080p() {
        val preset = PlatformPresets.YOUTUBE_1080P
        assertEquals("YouTube 1080p", preset.label)
        assertEquals(1920, preset.width)
        assertEquals(1080, preset.height)
        assertEquals(false, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("YouTube 1080p"))
        val ok = PresetCompliance.check(preset, 1920, 1080, 60.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_youtube_4k() {
        val preset = PlatformPresets.YOUTUBE_4K
        assertEquals("YouTube 4K", preset.label)
        assertEquals(3840, preset.width)
        assertEquals(2160, preset.height)
        assertEquals(false, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("YouTube 4K"))
        val ok = PresetCompliance.check(preset, 3840, 2160, 60.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_x_video() {
        val preset = PlatformPresets.X_VIDEO
        assertEquals("X Video", preset.label)
        assertEquals(1280, preset.width)
        assertEquals(720, preset.height)
        assertEquals(false, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("X Video"))
        val ok = PresetCompliance.check(preset, 1280, 720, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_threads() {
        val preset = PlatformPresets.THREADS
        assertEquals("Threads", preset.label)
        assertEquals(1080, preset.width)
        assertEquals(1920, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("Threads"))
        val ok = PresetCompliance.check(preset, 1080, 1920, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun platform_whatsapp_status() {
        val preset = PlatformPresets.WHATSAPP_STATUS
        assertEquals("WhatsApp Status", preset.label)
        assertEquals(720, preset.width)
        assertEquals(1280, preset.height)
        assertEquals(true, preset.isPortrait)
        assertTrue(preset.aspectRatio > 0.0)
        assertTrue(preset.bytesAtCeiling(60.0) > 0L)
        assertEquals(preset, PlatformPresets.byLabel("WhatsApp Status"))
        val ok = PresetCompliance.check(preset, 720, 1280, 30.0, 10.0, 1000L)
        assertTrue(ok.isEmpty(), ok.toString())
    }

    @Test fun sizeLimitBitrate() {
        val preset = PlatformPresets.WHATSAPP_STATUS
        val bitrate = PresetCompliance.bitrateFittingSizeLimit(preset, 60.0)
        assertNotNull(bitrate)
        assertTrue(bitrate!! in 0L..preset.maxVideoBitsPerSecond)
        assertNull(PresetCompliance.bitrateFittingSizeLimit(PlatformPresets.YOUTUBE_1080P, 60.0))
    }
}
