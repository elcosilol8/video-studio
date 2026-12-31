package com.rotalex.videostudio.core.engine.raster
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class DisplayListRasterizerTest {
    private val rasterizer = SoftwareRasterizer(2)

    @Test fun fillRectAndBackground() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                fillRect(Rect(10.0, 10.0, 50.0, 50.0), ArgbColor.RED)
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertEquals(ArgbColor.RED, out[30, 30])
        assertEquals(ArgbColor.WHITE, out[5, 5])
        assertTrue(list.isValid())
        assertEquals(2, list.size)
    }

    @Test fun circleAntialiasing() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                fillCircle(Vec2(50.0, 50.0), 30.0, Paint.fill(ArgbColor.BLACK))
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertEquals(ArgbColor.BLACK, out[50, 50])
        assertEquals(ArgbColor.WHITE, out[5, 5])
        // Edge pixels are gray, not pure black/white everywhere.
        var gray = 0
        for (y in 0 until 100) {
            for (x in 0 until 100) {
                val c = out[x, y]
                if (c.red in 1..254) gray++
            }
        }
        assertTrue(gray > 10, "expected antialiased edge pixels, got $gray")
    }

    @Test fun clipAndTransform() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                withSave {
                    clipRect(Rect(0.0, 0.0, 50.0, 100.0))
                    fillRect(Rect(0.0, 0.0, 100.0, 100.0), ArgbColor.BLUE)
                }
                withSave {
                    translate(60.0, 60.0)
                    fillRect(Rect(0.0, 0.0, 20.0, 20.0), ArgbColor.GREEN)
                }
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertEquals(ArgbColor.BLUE, out[25, 50])
        assertEquals(ArgbColor.WHITE, out[75, 25])
        assertEquals(ArgbColor.GREEN, out[70, 70])
    }

    @Test fun strokeAndDash() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                line(Vec2(10.0, 50.0), Vec2(90.0, 50.0), Paint.stroke(ArgbColor.BLACK, 6.0))
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertEquals(ArgbColor.BLACK, out[50, 50])
        assertEquals(ArgbColor.WHITE, out[50, 30])
        val dashed =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                strokePath(
                    Path.line(Vec2(0.0, 50.0), Vec2(100.0, 50.0)),
                    Paint(
                        Brush.Solid(ArgbColor.BLACK),
                        PaintStyle.Stroke,
                        StrokeStyle(6.0, dashPattern = listOf(10.0, 10.0)),
                    ),
                )
            }
        val dashOut = rasterizer.rasterize(dashed, 100, 100)
        assertEquals(ArgbColor.BLACK, dashOut[5, 50])
        assertEquals(ArgbColor.WHITE, dashOut[15, 50])
    }

    @Test fun gradientAndBlend() {
        val list =
            DisplayList.build {
                fillRect(
                    Rect(0.0, 0.0, 100.0, 100.0),
                    Paint.fill(
                        Brush.horizontal(
                            Rect(0.0, 0.0, 100.0, 100.0),
                            listOf(ArgbColor.BLACK, ArgbColor.WHITE),
                        ),
                    ),
                )
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertTrue(out[2, 50].red < 30)
        assertTrue(out[97, 50].red > 225)
        val blended =
            DisplayList.build {
                drawColor(ArgbColor.BLUE)
                op(
                    DrawOp.FillCircle(
                        Vec2(50.0, 50.0),
                        30.0,
                        Paint(Brush.Solid(ArgbColor.RED), blendMode = BlendMode.Multiply),
                    ),
                )
            }
        assertEquals(ArgbColor.BLACK, rasterizer.rasterize(blended, 100, 100)[50, 50])
    }

    @Test fun alphaLayerAndShadow() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                alphaLayer(0.5) { fillRect(Rect(0.0, 0.0, 100.0, 100.0), ArgbColor.BLACK) }
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertTrue(out[50, 50].red in 120..135)
        val shadowed =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                fillRRect(
                    Rect(30.0, 30.0, 70.0, 70.0),
                    8.0,
                    Paint.fill(ArgbColor.RED),
                    shadow = Shadow(Vec2(0.0, 8.0), 8.0, ArgbColor.rgba(0, 0, 0, 160)),
                )
            }
        val shadowOut = rasterizer.rasterize(shadowed, 100, 100)
        assertEquals(ArgbColor.RED, shadowOut[50, 50])
        assertTrue(shadowOut[50, 76].red < 240, "shadow below card")
        assertEquals(ArgbColor.WHITE, shadowOut[50, 10])
    }

    @Test fun imageAndText() {
        val img = PixelBuffer.filled(10, 10, ArgbColor.GREEN)
        val list =
            DisplayList.build {
                drawColor(ArgbColor.WHITE)
                image(img, Rect(10.0, 10.0, 60.0, 60.0))
                text("HI", Vec2(10.0, 90.0), TextStyle(fontSize = 28.0), Paint.fill(ArgbColor.BLACK))
            }
        val out = rasterizer.rasterize(list, 100, 100)
        assertEquals(ArgbColor.GREEN, out[35, 35])
        var dark = 0
        for (y in 60 until 95) for (x in 5 until 60) if (out[x, y].red < 80) dark++
        assertTrue(dark > 20, "text pixels drawn: $dark")
    }

    @Test fun backdropEffect() {
        val list =
            DisplayList.build {
                drawColor(ArgbColor.RED)
                op(DrawOp.ApplyBackdropEffect(BackdropEffectKind.Saturation, 0.0))
            }
        val out = rasterizer.rasterize(list, 40, 40)
        val c = out[20, 20]
        assertEquals(c.red, c.green)
        assertEquals(c.green, c.blue)
    }

    @Test fun validationAndHash() {
        val bad = DisplayList(listOf(DrawOp.Restore))
        assertFalse(bad.isValid())
        val unbalanced = DisplayList(listOf(DrawOp.Save))
        assertFalse(unbalanced.isValid())
        val good = DisplayList.build { fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.RED) }
        assertEquals(
            good.stableHash(),
            DisplayList
                .build {
                    fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.RED)
                }.stableHash(),
        )
        assertNotEquals(
            good.stableHash(),
            DisplayList
                .build {
                    fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.BLUE)
                }.stableHash(),
        )
        assertTrue(good.canonicalForm().contains("fillRect"))
        assertEquals(Rect(0.0, 0.0, 10.0, 10.0), good.bounds())
        val optimized =
            DisplayList
                .build {
                    fillRect(Rect(0.0, 0.0, 10.0, 10.0), ArgbColor.RED)
                    fillRect(Rect(500.0, 500.0, 510.0, 510.0), ArgbColor.BLUE)
                }.optimized(Rect(0.0, 0.0, 100.0, 100.0))
        assertEquals(1, optimized.size)
    }

    @Test fun countingAndCaching() {
        val counting = CountingRasterizer(SoftwareRasterizer(1))
        val caching = CachingRasterizer(counting, capacity = 2)
        val list = DisplayList.build { drawColor(ArgbColor.RED) }
        caching.rasterize(list, 20, 20)
        caching.rasterize(list, 20, 20)
        assertEquals(1, counting.renderCount)
        assertEquals(1, caching.hits)
        assertEquals(1, caching.misses)
        assertEquals(0.5, caching.hitRate(), 1e-9)
        assertTrue(rasterizer.capabilities.deterministic)
        assertTrue(rasterizer.capabilities.supportsBackdropEffects)
    }

    @Test fun deterministicOutput() {
        val scene = RasterBench.standardScenes(90, 160).first()
        val a = rasterizer.rasterize(scene.list, scene.width, scene.height, scene.background)
        val b = rasterizer.rasterize(scene.list, scene.width, scene.height, scene.background)
        assertTrue(a.contentEquals(b))
        assertEquals(a.checksum(), b.checksum())
    }
}
