package com.rotalex.videostudio.core.engine.raster
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PixelBufferSamplingEffectsTest {
    @Test fun bufferBasics() {
        val b = PixelBuffer.filled(10, 10, ArgbColor.RED)
        assertEquals(ArgbColor.RED, b[5, 5])
        b[0, 0] = ArgbColor.BLUE
        assertEquals(ArgbColor.BLUE, b[0, 0])
        b[-1, -1] = ArgbColor.GREEN // ignored
        assertEquals(ArgbColor.TRANSPARENT, b.getOr(-5, -5))
        assertEquals(100, b.pixelCount)
        assertTrue(b.coverage() == 1.0)
        val copy = b.copy()
        assertTrue(b.contentEquals(copy))
        copy[1, 1] = ArgbColor.BLACK
        assertFalse(b.contentEquals(copy))
        assertNotEquals(b.checksum(), copy.checksum())
    }

    @Test fun blitAndSubBuffer() {
        val base = PixelBuffer.filled(20, 20, ArgbColor.WHITE)
        val stamp = PixelBuffer.filled(5, 5, ArgbColor.BLACK)
        base.blit(stamp, 5, 5)
        assertEquals(ArgbColor.BLACK, base[7, 7])
        assertEquals(ArgbColor.WHITE, base[0, 0])
        val sub = base.subBuffer(Rect(5.0, 5.0, 10.0, 10.0))!!
        assertEquals(5, sub.width)
        assertEquals(ArgbColor.BLACK, sub[0, 0])
        assertNull(base.subBuffer(Rect(100.0, 100.0, 110.0, 110.0)))
        val flipped =
            PixelBuffer
                .checkerboard(4, 4, 2, ArgbColor.BLACK, ArgbColor.WHITE)
                .flippedHorizontally()
        assertEquals(4, flipped.width)
        val rotated = PixelBuffer(4, 2).rotated90Clockwise()
        assertEquals(2, rotated.width)
        assertEquals(4, rotated.height)
    }

    @Test fun scaleAndDownsample() {
        val b = PixelBuffer.horizontalGradient(100, 10, ArgbColor.BLACK, ArgbColor.WHITE)
        assertEquals(50, b.scaledNearest(50, 5).width)
        val bilinear = b.scaledBilinear(50, 5)
        assertTrue(bilinear[0, 0].red < bilinear[49, 0].red)
        val down = PixelBuffer.filled(8, 8, ArgbColor.RED).downsampled(2)
        assertEquals(4, down.width)
        assertEquals(ArgbColor.RED, down[0, 0])
        val half = PixelBuffer(2, 1)
        half[0, 0] = ArgbColor.BLACK
        half[1, 0] = ArgbColor.WHITE
        val avg = half.downsampled(2)
        assertTrue(avg[0, 0].red in 126..129)
    }

    @Test fun diffAndStats() {
        val a = PixelBuffer.filled(10, 10, ArgbColor.RED)
        val same = a.diff(a.copy())
        assertTrue(same.isIdentical())
        assertEquals(Double.POSITIVE_INFINITY, same.psnrDb)
        val b = PixelBuffer.filled(10, 10, ArgbColor.BLUE)
        val diff = a.diff(b)
        assertEquals(100, diff.differingPixels)
        assertEquals(255, diff.maxChannelDelta)
        assertTrue(diff.psnrDb < 20.0)
        assertEquals(ArgbColor.RED, a.averageColor())
        val hist = a.histogram(1)
        assertEquals(100, hist[255])
        val sparse = PixelBuffer(10, 10)
        sparse[3, 4] = ArgbColor.WHITE
        assertEquals(Rect(3.0, 4.0, 4.0, 5.0), sparse.contentBounds())
        assertNull(PixelBuffer(4, 4).contentBounds())
    }

    @Test fun sampling() {
        val img = PixelBuffer.horizontalGradient(100, 10, ArgbColor.BLACK, ArgbColor.WHITE)
        assertEquals(ArgbColor.BLACK, ImageSampler.sampleNearest(img, 0.0, 5.0))
        val mid = ImageSampler.sampleBilinear(img, 49.5, 5.0)
        assertTrue(mid.red in 120..135)
        val bicubic = ImageSampler.sampleBicubic(img, 49.5, 5.0)
        assertTrue(bicubic.red in 110..145)
        assertEquals(1.0, ImageSampler.catmullRomWeight(0.0), 1e-9)
        assertEquals(0.0, ImageSampler.catmullRomWeight(2.0), 1e-9)
        val decal = ImageSampler.sampleNearest(img, -10.0, 5.0, TileMode.Decal)
        assertEquals(ArgbColor.TRANSPARENT, decal)
        val repeated = ImageSampler.sampleNearest(img, 100.0, 5.0, TileMode.Repeat)
        assertEquals(ArgbColor.BLACK, repeated)
    }

    @Test fun mipChain() {
        val img = PixelBuffer.filled(64, 64, ArgbColor.GREEN)
        val chain = MipChain.build(img)
        assertTrue(chain.levelCount >= 6)
        assertEquals(32, chain.levels[1].width)
        assertEquals(ArgbColor.GREEN, chain.sample(10.0, 10.0, 2.0))
        assertEquals(0.0, MipChain.lodForScale(0.5), 1e-9)
        assertEquals(2.0, MipChain.lodForScale(4.0), 1e-9)
    }

    @Test fun colorMatrix() {
        assertTrue(ColorMatrix.identity().isIdentity())
        val gray = ColorMatrix.grayscale().apply(ArgbColor.RED)
        assertEquals(gray.red, gray.green)
        assertEquals(gray.green, gray.blue)
        assertEquals(ArgbColor.CYAN, ColorMatrix.invert().apply(ArgbColor.RED))
        val sepia = ColorMatrix.sepia().apply(ArgbColor.WHITE)
        assertTrue(sepia.red > sepia.blue)
        val composed = ColorMatrix.invert() * ColorMatrix.invert()
        assertTrue(composed.isIdentity(0.01))
        val swapped = ColorMatrix.channelPermutation(2, 1, 0).apply(ArgbColor.RED)
        assertEquals(ArgbColor.BLUE, swapped)
        val hue = ColorMatrix.hueRotate(120.0).apply(ArgbColor.RED)
        assertTrue(hue.green > hue.red)
    }

    @Test fun blurAndEffects() {
        val img = PixelBuffer(21, 21)
        img[10, 10] = ArgbColor.WHITE
        val blurred = BufferEffects.gaussianBlur(img, 2.0)
        assertTrue(blurred[10, 10].alpha in 1..254)
        assertTrue(blurred[11, 10].alpha > 0)
        assertEquals(img.checksum(), BufferEffects.gaussianBlur(img, 0.0).checksum())
        val boxed = BufferEffects.boxBlur(PixelBuffer.filled(10, 10, ArgbColor.RED), 2, 2)
        assertEquals(ArgbColor.RED, boxed[5, 5])
        val sharp = BufferEffects.sharpen(PixelBuffer.filled(10, 10, ArgbColor.GRAY))
        assertEquals(ArgbColor.GRAY, sharp[5, 5])
        val poster = BufferEffects.posterize(PixelBuffer.filled(4, 4, ArgbColor.rgb(100, 100, 100)), 2)
        assertTrue(poster[0, 0].red == 0 || poster[0, 0].red == 255)
        val inverted = BufferEffects.invert(PixelBuffer.filled(4, 4, ArgbColor.BLACK))
        assertEquals(ArgbColor.WHITE, inverted[0, 0])
        val noiseA = BufferEffects.noise(PixelBuffer.filled(8, 8, ArgbColor.GRAY), 0.5, 7L)
        val noiseB = BufferEffects.noise(PixelBuffer.filled(8, 8, ArgbColor.GRAY), 0.5, 7L)
        assertTrue(noiseA.contentEquals(noiseB))
    }

    @Test fun shadowMaskMorphology() {
        val img = PixelBuffer.filled(20, 20, ArgbColor.RED)
        val shadow = BufferEffects.dropShadow(img, Shadow(Vec2(0.0, 4.0), 6.0, ArgbColor.rgba(0, 0, 0, 128)))
        assertTrue(shadow.width > 20)
        assertTrue(shadow.coverage() > 0.1)
        val mask = AlphaMask.fromBuffer(img)
        assertEquals(1.0, mask.mean(), 1e-6)
        assertEquals(0.0, mask.inverted().mean(), 1e-6)
        val masked = BufferEffects.applyMask(img, AlphaMask(20, 20))
        assertEquals(0.0, masked.coverage(), 1e-9)
        val dilated = BufferEffects.dilateAlpha(img, 2)
        assertEquals(ArgbColor.RED, dilated[0, 0])
        val vignette = BufferEffects.vignette(PixelBuffer.filled(40, 40, ArgbColor.WHITE), 0.8)
        assertTrue(vignette[0, 0].red < vignette[20, 20].red)
        val pixelated =
            BufferEffects.pixelate(
                PixelBuffer.checkerboard(16, 16, 1, ArgbColor.BLACK, ArgbColor.WHITE),
                8,
            )
        assertTrue(pixelated[0, 0].red in 120..135)
    }
}
