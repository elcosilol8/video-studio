package com.rotalex.videostudio.core.engine.encode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PixelFormatsTest {
    @Test fun format0_yuv420p() {
        val format = PixelFormats.require("yuv420p")
        assertEquals("yuv420p", format.ffmpegName)
        assertEquals(12, format.bitsPerPixel)
        assertEquals(12 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 12L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format1_yuvj420p() {
        val format = PixelFormats.require("yuvj420p")
        assertEquals("yuvj420p", format.ffmpegName)
        assertEquals(12, format.bitsPerPixel)
        assertEquals(12 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 12L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format2_yuv422p() {
        val format = PixelFormats.require("yuv422p")
        assertEquals("yuv422p", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format3_yuv444p() {
        val format = PixelFormats.require("yuv444p")
        assertEquals("yuv444p", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format4_yuv410p() {
        val format = PixelFormats.require("yuv410p")
        assertEquals("yuv410p", format.ffmpegName)
        assertEquals(9, format.bitsPerPixel)
        assertEquals(9 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 9L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format5_yuv411p() {
        val format = PixelFormats.require("yuv411p")
        assertEquals("yuv411p", format.ffmpegName)
        assertEquals(12, format.bitsPerPixel)
        assertEquals(12 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 12L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format6_gray() {
        val format = PixelFormats.require("gray")
        assertEquals("gray", format.ffmpegName)
        assertEquals(8, format.bitsPerPixel)
        assertEquals(8 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 8L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format7_gray16le() {
        val format = PixelFormats.require("gray16le")
        assertEquals("gray16le", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format8_gray16be() {
        val format = PixelFormats.require("gray16be")
        assertEquals("gray16be", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format9_yuv420p10le() {
        val format = PixelFormats.require("yuv420p10le")
        assertEquals("yuv420p10le", format.ffmpegName)
        assertEquals(15, format.bitsPerPixel)
        assertEquals(15 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 15L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format10_yuv422p10le() {
        val format = PixelFormats.require("yuv422p10le")
        assertEquals("yuv422p10le", format.ffmpegName)
        assertEquals(20, format.bitsPerPixel)
        assertEquals(20 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 20L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format11_yuv444p10le() {
        val format = PixelFormats.require("yuv444p10le")
        assertEquals("yuv444p10le", format.ffmpegName)
        assertEquals(30, format.bitsPerPixel)
        assertEquals(30 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 30L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format12_yuv420p12le() {
        val format = PixelFormats.require("yuv420p12le")
        assertEquals("yuv420p12le", format.ffmpegName)
        assertEquals(18, format.bitsPerPixel)
        assertEquals(18 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 18L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format13_yuv422p12le() {
        val format = PixelFormats.require("yuv422p12le")
        assertEquals("yuv422p12le", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format14_yuv444p12le() {
        val format = PixelFormats.require("yuv444p12le")
        assertEquals("yuv444p12le", format.ffmpegName)
        assertEquals(36, format.bitsPerPixel)
        assertEquals(36 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 36L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format15_nv12() {
        val format = PixelFormats.require("nv12")
        assertEquals("nv12", format.ffmpegName)
        assertEquals(12, format.bitsPerPixel)
        assertEquals(12 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 12L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format16_nv21() {
        val format = PixelFormats.require("nv21")
        assertEquals("nv21", format.ffmpegName)
        assertEquals(12, format.bitsPerPixel)
        assertEquals(12 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 12L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format17_nv16() {
        val format = PixelFormats.require("nv16")
        assertEquals("nv16", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format18_nv24() {
        val format = PixelFormats.require("nv24")
        assertEquals("nv24", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format19_p010le() {
        val format = PixelFormats.require("p010le")
        assertEquals("p010le", format.ffmpegName)
        assertEquals(15, format.bitsPerPixel)
        assertEquals(15 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 15L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format20_p016le() {
        val format = PixelFormats.require("p016le")
        assertEquals("p016le", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format21_rgb24() {
        val format = PixelFormats.require("rgb24")
        assertEquals("rgb24", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format22_bgr24() {
        val format = PixelFormats.require("bgr24")
        assertEquals("bgr24", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format23_rgba() {
        val format = PixelFormats.require("rgba")
        assertEquals("rgba", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format24_bgra() {
        val format = PixelFormats.require("bgra")
        assertEquals("bgra", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format25_argb() {
        val format = PixelFormats.require("argb")
        assertEquals("argb", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format26_abgr() {
        val format = PixelFormats.require("abgr")
        assertEquals("abgr", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format27_rgb48le() {
        val format = PixelFormats.require("rgb48le")
        assertEquals("rgb48le", format.ffmpegName)
        assertEquals(48, format.bitsPerPixel)
        assertEquals(48 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 48L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format28_rgba64le() {
        val format = PixelFormats.require("rgba64le")
        assertEquals("rgba64le", format.ffmpegName)
        assertEquals(64, format.bitsPerPixel)
        assertEquals(64 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 64L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format29_gbrp() {
        val format = PixelFormats.require("gbrp")
        assertEquals("gbrp", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format30_gbrp10le() {
        val format = PixelFormats.require("gbrp10le")
        assertEquals("gbrp10le", format.ffmpegName)
        assertEquals(30, format.bitsPerPixel)
        assertEquals(30 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 30L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format31_gbrp12le() {
        val format = PixelFormats.require("gbrp12le")
        assertEquals("gbrp12le", format.ffmpegName)
        assertEquals(36, format.bitsPerPixel)
        assertEquals(36 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 36L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format32_gbrap() {
        val format = PixelFormats.require("gbrap")
        assertEquals("gbrap", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format33_yuv420p16le() {
        val format = PixelFormats.require("yuv420p16le")
        assertEquals("yuv420p16le", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format34_yuv422p16le() {
        val format = PixelFormats.require("yuv422p16le")
        assertEquals("yuv422p16le", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format35_yuv444p16le() {
        val format = PixelFormats.require("yuv444p16le")
        assertEquals("yuv444p16le", format.ffmpegName)
        assertEquals(48, format.bitsPerPixel)
        assertEquals(48 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 48L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format36_yuva420p() {
        val format = PixelFormats.require("yuva420p")
        assertEquals("yuva420p", format.ffmpegName)
        assertEquals(20, format.bitsPerPixel)
        assertEquals(20 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 20L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format37_yuva422p() {
        val format = PixelFormats.require("yuva422p")
        assertEquals("yuva422p", format.ffmpegName)
        assertEquals(24, format.bitsPerPixel)
        assertEquals(24 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 24L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format38_yuva444p() {
        val format = PixelFormats.require("yuva444p")
        assertEquals("yuva444p", format.ffmpegName)
        assertEquals(32, format.bitsPerPixel)
        assertEquals(32 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 32L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format39_rgb565le() {
        val format = PixelFormats.require("rgb565le")
        assertEquals("rgb565le", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format40_bgr565le() {
        val format = PixelFormats.require("bgr565le")
        assertEquals("bgr565le", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format41_rgb555le() {
        val format = PixelFormats.require("rgb555le")
        assertEquals("rgb555le", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format42_yuyv422() {
        val format = PixelFormats.require("yuyv422")
        assertEquals("yuyv422", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format43_uyvy422() {
        val format = PixelFormats.require("uyvy422")
        assertEquals("uyvy422", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format44_yvyu422() {
        val format = PixelFormats.require("yvyu422")
        assertEquals("yvyu422", format.ffmpegName)
        assertEquals(16, format.bitsPerPixel)
        assertEquals(16 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 16L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format45_pal8() {
        val format = PixelFormats.require("pal8")
        assertEquals("pal8", format.ffmpegName)
        assertEquals(8, format.bitsPerPixel)
        assertEquals(8 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 8L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format46_monow() {
        val format = PixelFormats.require("monow")
        assertEquals("monow", format.ffmpegName)
        assertEquals(1, format.bitsPerPixel)
        assertEquals(1 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 1L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun format47_monob() {
        val format = PixelFormats.require("monob")
        assertEquals("monob", format.ffmpegName)
        assertEquals(1, format.bitsPerPixel)
        assertEquals(1 / 8.0, format.bytesPerPixel, 1e-9)
        val frameBytes = format.frameBytes(1080, 1920)
        assertEquals(1080L * 1920L * 1L / 8L, frameBytes)
        assertTrue(frameBytes > 0L)
    }

    @Test fun catalogLookup() {
        assertEquals(PixelFormats.YUV420P, PixelFormats.byName("yuv420p"))
        assertNull(PixelFormats.byName("not-a-format"))
        assertThrows(IllegalArgumentException::class.java) { PixelFormats.require("nope") }
        assertTrue(PixelFormats.ALL.size >= 40)
    }

    @Test fun cheapestChoice() {
        assertEquals("yuv420p", PixelFormats.cheapest("4:2:0", needsAlpha = false)?.ffmpegName)
        assertTrue(PixelFormats.withAlpha().all { it.hasAlpha })
        assertTrue(PixelFormats.atMostBitsPerPixel(12).all { it.bitsPerPixel <= 12 })
    }

    @Test fun evenDimensionRequirement() {
        assertThrows(IllegalArgumentException::class.java) { PixelFormats.YUV420P.frameBytes(1079, 1920) }
        assertTrue(PixelFormats.RGB24.frameBytes(1079, 1919) > 0L)
    }

    @Test fun reelFrameSizes() {
        assertEquals(3110400L, PixelFormats.YUV420P.frameBytes(1080, 1920))
        assertEquals(8294400L, PixelFormats.RGBA.frameBytes(1080, 1920))
    }
}
