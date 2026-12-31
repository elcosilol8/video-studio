package com.rotalex.videostudio.core.engine.raster
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI

class GeometryColorTest {
    @Test fun vecMath() {
        val a = Vec2(3.0, 4.0)
        assertEquals(5.0, a.length(), 1e-9)
        assertEquals(Vec2(4.0, 6.0), a + Vec2(1.0, 2.0))
        assertEquals(11.0, a.dot(Vec2(1.0, 2.0)), 1e-9)
        assertEquals(1.0, a.normalized().length(), 1e-9)
        assertEquals(Vec2.ZERO, Vec2.ZERO.normalized())
        assertEquals(Vec2(1.5, 2.0), Vec2.ZERO.lerp(a, 0.5))
        assertEquals(5.0, Vec2.ZERO.distanceTo(a), 1e-9)
        assertEquals(0.0, Vec2(1.0, 0.0).angle(), 1e-9)
        assertEquals(Vec2(0.0, 1.0).x, Vec2(1.0, 0.0).rotate(PI / 2).x, 1e-9)
    }

    @Test fun rectOps() {
        val r = Rect(0.0, 0.0, 10.0, 20.0)
        assertEquals(200.0, r.area(), 1e-9)
        assertTrue(r.contains(Vec2(5.0, 5.0)))
        assertFalse(r.contains(Vec2(11.0, 5.0)))
        assertEquals(Rect(0.0, 0.0, 15.0, 20.0), r.union(Rect(5.0, 0.0, 15.0, 10.0)))
        assertEquals(Rect(5.0, 0.0, 10.0, 10.0), r.intersection(Rect(5.0, 0.0, 15.0, 10.0)))
        assertTrue(r.intersection(Rect(20.0, 20.0, 30.0, 30.0)).isEmpty())
        assertEquals(Vec2(5.0, 10.0), r.center())
        assertEquals(Rect(-2.0, -2.0, 12.0, 22.0), r.inflate(2.0))
        assertEquals(Rect(0.0, 0.0, 10.0, 20.0), Rect.EMPTY.union(r))
        assertEquals(Rect(1.0, 2.0, 4.0, 6.0), Rect.bounding(listOf(Vec2(1.0, 6.0), Vec2(4.0, 2.0))))
    }

    @Test fun sizeFitFill() {
        val s = Size2(100.0, 50.0)
        assertEquals(2.0, s.aspectRatio(), 1e-9)
        assertEquals(Size2(200.0, 100.0), s.fittedInto(Size2(200.0, 200.0)))
        assertEquals(Size2(400.0, 200.0), s.filledInto(Size2(200.0, 200.0)))
    }

    @Test fun transformComposeInverse() {
        val t = Transform.translate(10.0, 20.0) * Transform.scale(2.0)
        assertEquals(Vec2(12.0, 22.0), t.map(Vec2(1.0, 1.0)))
        assertEquals(Vec2(1.0, 1.0).x, t.inverse().map(t.map(Vec2(1.0, 1.0))).x, 1e-9)
        assertTrue(Transform.IDENTITY.isIdentity())
        assertNull(Transform.scale(0.0, 1.0).inverseOrNull())
        val rot = Transform.rotateAbout(PI / 2, Vec2(10.0, 10.0))
        assertEquals(10.0, rot.map(Vec2(10.0, 10.0)).x, 1e-9)
        val trs = Transform.trs(Vec2(100.0, 50.0), 0.0, Vec2(2.0, 2.0), Vec2(10.0, 10.0))
        assertEquals(Vec2(100.0, 50.0), trs.map(Vec2(10.0, 10.0)))
        assertEquals(4.0, Transform.scale(2.0).determinant(), 1e-9)
        val mapped = Transform.translate(5.0, 5.0).mapRect(Rect(0.0, 0.0, 10.0, 10.0))
        assertEquals(Rect(5.0, 5.0, 15.0, 15.0), mapped)
    }

    @Test fun angleHelpers() {
        assertEquals(PI, degreesToRadians(180.0), 1e-9)
        assertEquals(180.0, radiansToDegrees(PI), 1e-9)
        assertTrue(abs(angleDelta(3.0, -3.0)) < 0.3)
        assertEquals(0.5, smoothstep(0.5), 1e-9)
        assertEquals(1.0, clamp01(2.0), 1e-9)
    }

    private fun abs(v: Double) = kotlin.math.abs(v)

    @Test fun colorChannelsAndHex() {
        val c = ArgbColor.rgba(10, 20, 30, 40)
        assertEquals(40, c.alpha)
        assertEquals(10, c.red)
        assertEquals(20, c.green)
        assertEquals(30, c.blue)
        assertEquals("#FF0A1128", ArgbColor.rgb(10, 17, 40).toHexString())
        assertEquals(ArgbColor.rgb(10, 17, 40), ArgbColor.parseHex("#0A1128"))
        assertEquals(ArgbColor.rgb(255, 0, 0), ArgbColor.parseHex("#F00"))
        assertEquals(ArgbColor.rgba(10, 17, 40, 128), ArgbColor.parseHex("#800A1128"))
        assertThrows(IllegalArgumentException::class.java) { ArgbColor.parseHex("#XYZ") }
    }

    @Test fun colorMath() {
        assertEquals(
            ArgbColor.rgb(128, 128, 128),
            ArgbColor.BLACK.lerp(ArgbColor.WHITE, 0.5).let {
                ArgbColor.rgb(it.red, it.green, it.blue)
            },
        )
        assertTrue(ArgbColor.WHITE.luminance() > 0.99)
        assertTrue(ArgbColor.BLACK.luminance() < 0.01)
        assertTrue(ArgbColor.WHITE.contrastRatio(ArgbColor.BLACK) > 20.0)
        assertEquals(ArgbColor.WHITE, ArgbColor.BLACK.inverted())
        val premul = ArgbColor.rgba(255, 0, 0, 128)
        val roundTrip = ArgbColor.fromPremultipliedInt(premul.toPremultipliedInt())
        assertEquals(128, roundTrip.alpha)
        assertTrue(roundTrip.red > 250)
        assertEquals(0, ArgbColor.TRANSPARENT.toPremultipliedInt())
        assertTrue(ArgbColor.RED.withAlphaFactor(0.5).alpha in 127..128)
    }

    @Test fun hslHsvRoundTrip() {
        val red = ArgbColor.RED
        assertEquals(0.0, red.toHsl().hue, 1.0)
        assertEquals(red, ArgbColor.fromHsl(red.toHsl()))
        assertEquals(red, ArgbColor.fromHsv(red.toHsv()))
        val cyan = ArgbColor.CYAN
        assertEquals(180.0, cyan.toHsl().hue, 1.0)
        assertEquals(ArgbColor.BLUE, ArgbColor.fromHsl(Hsl(240.0, 1.0, 0.5)))
        assertEquals(180.0, Hsl(0.0, 1.0, 0.5).complement().hue, 1e-9)
    }

    @Test fun gradientStops() {
        val stops = evenStops(listOf(ArgbColor.BLACK, ArgbColor.WHITE))
        assertEquals(ArgbColor.BLACK, sampleGradientStops(stops, 0.0))
        assertEquals(ArgbColor.WHITE, sampleGradientStops(stops, 1.0))
        val mid = sampleGradientStops(stops, 0.5)
        assertTrue(mid.red in 126..129)
        assertEquals(ArgbColor.BLACK, sampleGradientStops(stops, -1.0))
        assertTrue(validateGradientStops(emptyList()).isNotEmpty())
        assertTrue(validateGradientStops(stops).isEmpty())
    }
}
