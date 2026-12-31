package com.rotalex.videostudio.core.engine.motion2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

class ParticlesTransitionsTest {
    private val box = Rect2(0.0, 0.0, 270.0, 480.0)

    @Test
    fun confettiIsDeterministicAndFinite() {
        val a = ConfettiEngine(Vec2(135.0, 420.0), count = 80, seed = 9L)
        val b = ConfettiEngine(Vec2(135.0, 420.0), count = 80, seed = 9L)
        assertEquals(
            a.particlesAt(0.8).map { it.position },
            b.particlesAt(0.8).map { it.position },
        )
        assertTrue(a.particlesAt(0.8).isNotEmpty())
        assertTrue(a.particlesAt(10.0).isEmpty())
        // Pieces first rise above origin, later fall below launch height.
        val early = a.particlesAt(0.35)
        assertTrue(early.any { it.position.y < 420.0 })
        val late = a.particlesAt(2.2)
        assertTrue(late.isEmpty() || late.all { it.alpha <= 1.0 })
        assertEquals(
            a.frameAt(0.8).contentHash(),
            ConfettiEngine(Vec2(135.0, 420.0), count = 80, seed = 9L).frameAt(0.8).contentHash(),
        )
    }

    @Test
    fun precipitationWrapsInsideBox() {
        for (kind in PrecipitationEngine.Kind.entries) {
            val engine = PrecipitationEngine(box, count = 60, kind = kind)
            val particles = engine.particlesAt(3.7)
            assertEquals(60, particles.size)
            assertTrue(particles.all { it.position.y in box.top..box.bottom })
            assertTrue(engine.frameAt(3.7).commands.isNotEmpty())
        }
    }

    @Test
    fun bouncePileSettles() {
        val engine = BouncePileEngine(box.inset(16.0, 60.0), count = 18)
        val early = engine.ballsAt(0.15)
        assertTrue(early.any { !it.settled })
        val late = engine.ballsAt(9.0)
        assertTrue(late.all { it.settled }, "all settled")
        assertTrue(late.all { it.squashY == 1.0 })
        // Squash happens near contact during the fall.
        var sawSquash = false
        for (i in 0..300) {
            if (engine.ballsAt(i * 0.01).any { it.squashY < 0.92 }) sawSquash = true
        }
        assertTrue(sawSquash)
        assertTrue(engine.frameAt(1.0).commands.isNotEmpty())
    }

    @Test
    fun lissajousAndOrbits() {
        val lissajous = LissajousEngine(box.center, 90.0, 130.0, freqX = 3.0, freqY = 2.0)
        val p = lissajous.pointAt(0.7)
        assertTrue(abs(p.x - box.center.x) <= 90.0)
        assertTrue(abs(p.y - box.center.y) <= 130.0)
        assertTrue(lissajous.frameAt(1.2).commands.size > 40)
        val orbits =
            OrbitEngine(
                box.center,
                listOf(
                    OrbitBody(60.0, 3.0, 9.0, Rgba.WHITE),
                    OrbitBody(110.0, 6.0, 12.0, Rgba.WHITE, phase = 2.0, ring = true),
                ),
            )
        val states = orbits.statesAt(1.0)
        assertEquals(2, states.size)
        assertTrue(states.all { it.depth in -1.0..1.0 })
        assertTrue(orbits.frameAt(1.0).commands.isNotEmpty())
        val spiro = SpirographEngine(box.center, 90.0, 34.0, 52.0)
        assertTrue(spiro.closingTheta() > 0.0)
        assertTrue(spiro.frameAt(0.6, 1.0).commands.isNotEmpty())
    }

    @Test
    fun particleTextFormsWord() {
        val engine = ParticleTextEngine("HAZLO", box.inset(18.0, 170.0))
        assertTrue(engine.particleCount > 40)
        val formedAt = 0.4 + 1.5 + 0.4
        assertTrue(
            engine.formedFractionAt(formedAt) > 0.85,
            "formed ${engine.formedFractionAt(formedAt)}",
        )
        assertTrue(engine.formedFractionAt(0.05) < 0.3)
        assertTrue(engine.frameAt(formedAt).commands.isNotEmpty())
        assertTrue(BitmapFont5x7.supports('A'))
        assertFalse(BitmapFont5x7.supports('€'))
    }

    @Test
    fun boidsSeekIsRepeatableForwardAndBackward() {
        val a = BoidsEngine(box, count = 36, seed = 8L)
        val forward = a.stateAt(1.5).first
        val backward = a.stateAt(0.5).first
        val again = a.stateAt(1.5).first
        assertEquals(forward, again)
        val fresh = BoidsEngine(box, count = 36, seed = 8L)
        assertEquals(backward, fresh.stateAt(0.5).first)
        // Flock stays near the box (soft walls).
        assertTrue(forward.all { it.x in -40.0..box.width + 40.0 })
        assertTrue(a.frameAt(1.5).commands.size == 36)
    }

    @Test
    fun springMeshAndFireworksAndBubbles() {
        val mesh = SpringMeshEngine(box.inset(16.0, 60.0), cols = 8, rows = 10)
        val node = mesh.nodeAt(4, 5, 1.3)
        assertTrue(node.x.isFinite() && node.y.isFinite())
        assertTrue(mesh.frameAt(1.3).commands.isNotEmpty())
        val fireworks = FireworksEngine(box, bursts = 4)
        assertTrue(fireworks.totalDuration > 2.0)
        var sawCommands = false
        for (i in 0..40) {
            if (fireworks.frameAt(i * 0.12).commands.isNotEmpty()) sawCommands = true
        }
        assertTrue(sawCommands)
        val bubbles = BubblesEngine(box, count = 24)
        assertTrue(bubbles.frameAt(2.0).commands.isNotEmpty())
        val well = GravityWellEngine(box.center, count = 30)
        val pos = well.positionOf(0, 1.0)
        assertTrue(pos.distanceTo(box.center) > 5.0)
        assertTrue(well.frameAt(1.0).commands.isNotEmpty())
    }

    @Test
    fun transitionCoverageGrows() {
        for (kind in TransitionKind.entries) {
            val engine = TransitionEngine(box, kind)
            assertEquals(0.0, engine.coverageAt(0.0, 24), 1e-9, kind.name)
            assertEquals(1.0, engine.coverageAt(1.0, 24), 1e-9, kind.name)
            val mid = engine.coverageAt(0.5, 36)
            assertTrue(mid in 0.05..0.98, "${kind.name} mid coverage $mid")
        }
    }

    @Test
    fun wipeCoverageIsMonotonic() {
        val engine = TransitionEngine(box, TransitionKind.WIPE_RIGHT)
        var prev = -1.0
        for (i in 0..10) {
            val coverage = engine.coverageAt(i / 10.0, 30)
            assertTrue(coverage >= prev - 0.02)
            prev = coverage
        }
        val iris = TransitionEngine(box, TransitionKind.IRIS_CIRCLE)
        assertTrue(iris.stateAt(0.5).decoration.isNotEmpty())
        assertTrue(iris.stateAt(0.0).clipPolygons.isEmpty())
    }

    @Test
    fun cardFlipFacesAndShade() {
        val flip = CardFlipEngine(box.inset(46.0, 130.0))
        val front = flip.stateAt(0.0)
        assertFalse(front.showingBack)
        assertEquals(1.0, front.scaleX, 1e-9)
        val edge = flip.stateAt(0.5)
        assertTrue(edge.scaleX < 0.05, "edge-on ${edge.scaleX}")
        val back = flip.stateAt(1.0)
        assertTrue(back.showingBack)
        assertEquals(1.0, back.scaleX, 1e-9)
        assertTrue(flip.frameAt(0.5, 0.3, Rgba.WHITE, Rgba.BLACK, "A", "B").commands.isNotEmpty())
        assertTrue(lightSweep(box, 0.5).isNotEmpty())
        assertTrue(lightSweep(box, 0.0).isEmpty())
    }

    @Test
    fun tunnelStarfieldDolly() {
        val tunnel = RingTunnelEngine(box.center, 170.0, ringCount = 14)
        val rings = tunnel.ringsAt(1.1)
        assertEquals(14, rings.size)
        assertTrue(rings.zipWithNext().all { (a, b) -> b.depth >= a.depth })
        assertTrue(rings.all { it.radius > 0.0 })
        assertTrue(tunnel.frameAt(1.1).commands.isNotEmpty())
        assertTrue(StarfieldEngine(box, count = 60).frameAt(1.4).commands.isNotEmpty())
        val dolly = dollyZoomAt(0.5)
        assertTrue(dolly.backgroundScale > 1.2)
        assertEquals(1.0, dollyZoomAt(0.0).backgroundScale, 1e-9)
    }

    @Test
    fun camera2dMath() {
        val a = Camera2D(Vec2(0.0, 0.0), zoom = 1.0)
        val b = Camera2D(Vec2(100.0, 50.0), zoom = 4.0)
        val mid = a.lerpTo(b, 0.5)
        assertEquals(2.0, mid.zoom, 0.01) // geometric mean
        val shaken = Camera2D.handheld(a, 1.3, amplitude = 4.0)
        assertTrue(shaken.center.distanceTo(a.center) < 12.0)
        assertEquals(a, Camera2D.impactShake(a, 0.5, eventTime = 1.0))
        val impacted = Camera2D.impactShake(a, 1.02, eventTime = 1.0, strength = 10.0)
        assertTrue(impacted.center.distanceTo(a.center) <= 14.0)
    }

    @Test
    fun themeMorphEndpoints() {
        val from = Rgba.fromHex("#0A1128")
        val to = Rgba.fromHex("#FFC300")
        val engine = ThemeMorphEngine(box, from, to, Vec2(230.0, 60.0))
        assertEquals(from.r, engine.backgroundAt(0.0).r, 0.02)
        assertEquals(to.r, engine.backgroundAt(1.0).r, 0.02)
        assertTrue(engine.expandingShapeAt(0.6).size >= 12)
        assertTrue(engine.frameAt(0.5, 0.6).commands.isNotEmpty())
        val role = engine.roleColorAt(Rgba.BLACK, Rgba.WHITE, 1.0, roleIndex = 0)
        assertTrue(role.r > 0.9)
    }

    @Test
    fun shapeMorphEndpointsAndChain() {
        val circle = PathMath.circlePoints(box.center, 80.0, 48)
        val star = PathMath.star(box.center, 95.0, 42.0, 5)
        val atStart = ShapeMorph.morph(circle, star, 0.0, samples = 64)
        val atEnd = ShapeMorph.morph(circle, star, 1.0, samples = 64)
        assertEquals(64, atStart.size)
        val startArea = abs(PathMath.polygonArea(atStart))
        val endArea = abs(PathMath.polygonArea(atEnd))
        assertTrue(startArea > endArea, "circle area > star area")
        val chain =
            ShapeMorph.chainAt(
                listOf(circle, star, circle),
                t = 0.1,
                morphSeconds = 1.0,
                holdSeconds = 0.5,
            )
        assertEquals(96, chain.size)
        assertTrue(
            ShapeMorph
                .frameAt(0.5, circle, star, 0.5, Rgba.WHITE, Rgba.BLACK)
                .commands
                .isNotEmpty(),
        )
    }

    @Test
    fun shiftAndScaleCommands() {
        val scene =
            listOf(
                DrawCommand.Circle(Vec2(10.0, 10.0), 5.0, Paint(Rgba.WHITE)),
                DrawCommand.Line(Vec2(0.0, 0.0), Vec2(20.0, 0.0), Paint(Rgba.WHITE)),
            )
        val shifted = shiftCommands(scene, Vec2(100.0, 50.0))
        val circle = shifted[0] as DrawCommand.Circle
        assertEquals(Vec2(110.0, 60.0), circle.center)
        val scaled = scaleCommands(scene, Vec2.ZERO, 2.0)
        val scaledCircle = scaled[0] as DrawCommand.Circle
        assertEquals(10.0, scaledCircle.radius, 1e-9)
        assertEquals(Vec2(20.0, 20.0), scaledCircle.center)
        val offsets = parallaxOffsets(Vec2(40.0, 0.0), listOf(0.0, 0.5, 1.0))
        assertEquals(-40.0, offsets[0].x, 1e-9)
        assertEquals(0.0, offsets[2].x, 1e-9)
        assertTrue(sqrt(2.0) > 1.4)
    }
}
