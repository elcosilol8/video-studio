package com.rotalex.videostudio.core.engine.raster
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PathBrushBlendTest {
    @Test fun pathBoundsAndContains() {
        val r = Path.rect(Rect(0.0, 0.0, 100.0, 50.0))
        assertEquals(Rect(0.0, 0.0, 100.0, 50.0), r.bounds())
        assertTrue(r.contains(Vec2(50.0, 25.0)))
        assertFalse(r.contains(Vec2(150.0, 25.0)))
        assertEquals(300.0, r.length(), 1.0)
        val circle = Path.circle(Vec2(50.0, 50.0), 40.0)
        assertTrue(circle.contains(Vec2(50.0, 50.0)))
        assertFalse(circle.contains(Vec2(95.0, 95.0)))
        assertTrue(circle.length() > 240.0 && circle.length() < 260.0)
    }

    @Test fun fillRules() {
        // Two overlapping rects: center has winding 2.
        val path = Path.rect(Rect(0.0, 0.0, 60.0, 60.0)) + Path.rect(Rect(30.0, 30.0, 90.0, 90.0))
        assertTrue(path.contains(Vec2(45.0, 45.0), FillRule.NonZero))
        assertFalse(path.contains(Vec2(45.0, 45.0), FillRule.EvenOdd))
        assertTrue(path.contains(Vec2(15.0, 15.0), FillRule.EvenOdd))
    }

    @Test fun flattenAndPointAt() {
        val line = Path.line(Vec2(0.0, 0.0), Vec2(100.0, 0.0))
        assertEquals(100.0, line.length(), 1e-9)
        assertEquals(Vec2(25.0, 0.0), line.pointAtDistance(25.0))
        assertEquals(Vec2(100.0, 0.0), line.pointAtDistance(500.0))
        val curve = PathBuilder().moveTo(0.0, 0.0).cubicTo(0.0, 100.0, 100.0, 100.0, 100.0, 0.0).build()
        val flat = curve.flatten(0.5)
        assertTrue(flat.vertexCount() > 4)
        assertTrue(curve.tightBounds().height > 50.0)
        assertEquals(Vec2(50.0, 75.0).y, cubicAt(Vec2(0.0, 0.0), Vec2(0.0, 100.0), Vec2(100.0, 100.0), Vec2(100.0, 0.0), 0.5).y, 1e-9)
    }

    @Test fun dashedPath() {
        val line = Path.line(Vec2(0.0, 0.0), Vec2(100.0, 0.0))
        val dashed = line.dashed(listOf(10.0, 10.0))
        assertEquals(50.0, dashed.length(), 1.0)
        assertEquals(line, line.dashed(emptyList()))
        val star = Path.star(Vec2(0.0, 0.0), 50.0, 20.0, 5)
        assertTrue(star.contains(Vec2(0.0, 0.0)))
        assertEquals(1, Path.rect(Rect(0.0, 0.0, 1.0, 1.0)).subpathCount())
    }

    @Test fun transformedPath() {
        val moved =
            Path
                .rect(Rect(0.0, 0.0, 10.0, 10.0))
                .transformed(Transform.translate(100.0, 0.0))
        assertEquals(100.0, moved.bounds().left, 1e-9)
        assertTrue(Path.EMPTY.isEmpty())
        assertFalse(PathBuilder().moveTo(Double.NaN, 0.0).build().hasFiniteCoordinates())
    }

    @Test fun brushes() {
        val solid = Brush.Solid(ArgbColor.RED)
        assertEquals(ArgbColor.RED, solid.sample(5.0, 5.0))
        assertTrue(solid.isOpaqueSolid())
        val linear = Brush.linear(Vec2(0.0, 0.0), Vec2(100.0, 0.0), ArgbColor.BLACK, ArgbColor.WHITE)
        assertEquals(ArgbColor.BLACK, linear.sample(0.0, 0.0))
        assertEquals(ArgbColor.WHITE, linear.sample(100.0, 0.0))
        assertTrue(linear.sample(50.0, 0.0).red in 126..129)
        val radial =
            Brush.RadialGradient(
                Vec2(0.0, 0.0),
                100.0,
                listOf(GradientStop(0.0, ArgbColor.WHITE), GradientStop(1.0, ArgbColor.BLACK)),
            )
        assertEquals(ArgbColor.WHITE, radial.sample(0.0, 0.0))
        assertEquals(ArgbColor.BLACK, radial.sample(200.0, 0.0))
        val sweep =
            Brush.SweepGradient(
                Vec2(0.0, 0.0),
                0.0,
                listOf(GradientStop(0.0, ArgbColor.BLACK), GradientStop(1.0, ArgbColor.WHITE)),
            )
        assertTrue(sweep.sample(10.0, 0.0).red < 10)
        assertTrue(solid.withAlphaFactor(0.5).sample(0.0, 0.0).alpha in 127..128)
        assertEquals("solid", solid.kindName())
        assertTrue(Brush.Pattern(PixelBuffer.filled(4, 4, ArgbColor.BLUE)).sample(1.0, 1.0).blue > 200)
    }

    @Test fun tileModes() {
        assertEquals(1.0, tileCoordinate(2.0, TileMode.Clamp))
        assertEquals(0.25, tileCoordinate(1.25, TileMode.Repeat)!!, 1e-9)
        assertEquals(0.75, tileCoordinate(1.25, TileMode.Mirror)!!, 1e-9)
        assertNull(tileCoordinate(1.5, TileMode.Decal))
        assertEquals(0.5, tileCoordinate(0.5, TileMode.Decal)!!, 1e-9)
    }

    @Test fun blendChannels() {
        assertEquals(0.25, BlendMath.blendChannel(BlendMode.Multiply, 0.5, 0.5), 1e-9)
        assertEquals(0.75, BlendMath.blendChannel(BlendMode.Screen, 0.5, 0.5), 1e-9)
        assertEquals(0.5, BlendMath.blendChannel(BlendMode.Overlay, 0.5, 0.5), 1e-9)
        assertEquals(0.0, BlendMath.blendChannel(BlendMode.Difference, 0.5, 0.5), 1e-9)
        assertEquals(0.3, BlendMath.blendChannel(BlendMode.Darken, 0.3, 0.8), 1e-9)
        assertEquals(0.8, BlendMath.blendChannel(BlendMode.Lighten, 0.3, 0.8), 1e-9)
        assertEquals(1.0, BlendMath.blendChannel(BlendMode.ColorDodge, 0.5, 1.0), 1e-9)
        assertEquals(0.0, BlendMath.blendChannel(BlendMode.ColorBurn, 0.5, 0.0), 1e-9)
        assertEquals(0.5, BlendMath.blendChannel(BlendMode.SoftLight, 0.5, 0.5), 0.01)
        assertEquals(1.0, BlendMath.blendChannel(BlendMode.Plus, 0.7, 0.7), 1e-9)
    }

    @Test fun compositeModes() {
        val red = ArgbColor.RED
        val blue = ArgbColor.BLUE
        assertEquals(red, BlendMath.composite(BlendMode.Normal, red, blue))
        assertEquals(blue, BlendMath.composite(BlendMode.Dst, red, blue))
        assertEquals(red, BlendMath.composite(BlendMode.Src, red, blue))
        assertEquals(ArgbColor.TRANSPARENT, BlendMath.composite(BlendMode.Clear, red, blue))
        assertEquals(ArgbColor.BLACK, BlendMath.composite(BlendMode.Multiply, red, blue))
        val half = BlendMath.composite(BlendMode.Normal, red.withAlpha(128), blue)
        assertTrue(half.red in 120..135 && half.blue in 120..135)
        // Non-separable: luminosity of red over blue keeps blue hue-ish, red lum.
        val lum = BlendMath.blendColor(BlendMode.Luminosity, red, blue)
        assertEquals(BlendMath.lum(1.0, 0.0, 0.0), BlendMath.lum(lum.redF(), lum.greenF(), lum.blueF()), 0.02)
        val hue = BlendMath.blendColor(BlendMode.Hue, red, ArgbColor.rgb(0, 128, 0))
        assertTrue(hue.red > hue.green)
        assertEquals(BlendMode.Multiply, BlendMode.parse("multiply"))
        assertEquals(BlendMode.ColorDodge, BlendMode.parse("color-dodge"))
        assertTrue(BlendMode.Multiply.isSeparable())
        assertTrue(BlendMode.Hue.isNonSeparable())
        assertTrue(BlendMode.SrcIn.isPorterDuff())
    }

    @Test fun paintValidation() {
        assertTrue(Paint.fill(ArgbColor.RED).validate().isEmpty())
        assertTrue(Paint.stroke(ArgbColor.RED, 0.0).validate().isNotEmpty())
        assertTrue(StrokeStyle.dashed(2.0, 6.0, 4.0).isDashed())
        assertFalse(StrokeStyle.solid(2.0).isDashed())
        assertTrue(Paint.fill(ArgbColor.RED).fills())
        assertTrue(Paint.stroke(ArgbColor.RED, 2.0).strokes())
    }
}
