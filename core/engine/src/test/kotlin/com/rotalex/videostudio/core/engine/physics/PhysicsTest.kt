package com.rotalex.videostudio.core.engine.physics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

class VecTest {
    @Test
    fun `vec2 algebra`() {
        val a = Vec2(3.0, 4.0)
        assertEquals(5.0, a.length, 1e-12)
        assertEquals(11.0, a.dot(Vec2(1.0, 2.0)), 1e-12)
        assertEquals(2.0, a.cross(Vec2(1.0, 2.0)), 1e-12)
        assertEquals(Vec2(0.6, 0.8), a.normalized())
        assertEquals(Vec2.ZERO, Vec2.ZERO.normalized())
        assertEquals(Vec2(-4.0, 3.0), a.perpendicular())
        assertEquals(5.0, Vec2.ZERO.distanceTo(a), 1e-12)
        assertEquals(Vec2(1.5, 2.0), Vec2.ZERO.lerp(a, 0.5))
        assertEquals(Vec2(6.0, 8.0), 2.0 * a)
        val reflected = Vec2(1.0, -1.0).reflect(Vec2(0.0, 1.0))
        assertEquals(Vec2(1.0, 1.0), reflected)
        assertEquals(2.5, a.clampLength(2.5).length, 1e-12)
    }

    @Test
    fun `vec3 algebra`() {
        val x = Vec3.UNIT_X
        val y = Vec3.UNIT_Y
        assertEquals(Vec3.UNIT_Z, x.cross(y))
        assertEquals(0.0, x.dot(y), 1e-12)
        assertEquals(sqrt(14.0), Vec3(1.0, 2.0, 3.0).length, 1e-12)
        assertEquals(Vec3(1.0, 2.0, 3.0), Vec3(-1.0, 2.0, -3.0).abs())
    }
}

class SeededRngTest {
    @Test
    fun `same seed same stream`() {
        val a = SeededRng(42L)
        val b = SeededRng(42L)
        repeat(1000) { assertEquals(a.nextLong(), b.nextLong()) }
        val c = SeededRng(43L)
        val d = SeededRng(42L)
        assertTrue((0 until 10).any { c.nextLong() != d.nextLong() })
    }

    @Test
    fun `ranges respected`() {
        val rng = SeededRng(7L)
        repeat(10_000) {
            val value = rng.nextInt(6)
            assertTrue(value in 0 until 6)
            val d = rng.nextDouble()
            assertTrue(d >= 0.0 && d < 1.0)
            val ranged = rng.nextDouble(-2.0, 3.0)
            assertTrue(ranged >= -2.0 && ranged < 3.0)
        }
    }

    @Test
    fun `distribution sanity`() {
        val rng = SeededRng(123L)
        val n = 20_000
        var sum = 0.0
        repeat(n) { sum += rng.nextDouble() }
        assertEquals(0.5, sum / n, 0.02)
        var gaussianSum = 0.0
        var gaussianSq = 0.0
        repeat(n) {
            val g = rng.nextGaussian()
            gaussianSum += g
            gaussianSq += g * g
        }
        assertEquals(0.0, gaussianSum / n, 0.05)
        assertEquals(1.0, gaussianSq / n, 0.1)
    }

    @Test
    fun `state snapshot restores stream`() {
        val rng = SeededRng(99L)
        repeat(10) { rng.nextLong() }
        val snapshot = rng.snapshotState()
        val expected = List(10) { rng.nextLong() }
        rng.restoreState(snapshot)
        assertEquals(expected, List(10) { rng.nextLong() })
        val restored = SeededRng.fromState(snapshot)
        assertEquals(expected, List(10) { restored.nextLong() })
    }

    @Test
    fun `spatial sampling inside shapes`() {
        val rng = SeededRng(5L)
        repeat(1000) {
            assertTrue(rng.nextInDisk(10.0).length <= 10.0)
            val annulus = rng.nextInAnnulus(5.0, 10.0).length
            assertTrue(annulus >= 5.0 - 1e-9 && annulus <= 10.0 + 1e-9)
            assertEquals(1.0, rng.nextUnitVec2().length, 1e-9)
        }
    }
}

class FieldsTest {
    @Test
    fun `noise bounded deterministic continuous`() {
        val noise = GradientNoise(3L)
        assertEquals(noise.noise2(1.3, 2.7), GradientNoise(3L).noise2(1.3, 2.7), 0.0)
        var maxAbs = 0.0
        var x = -5.0
        while (x < 5.0) {
            var y = -5.0
            while (y < 5.0) {
                maxAbs = maxOf(maxAbs, abs(noise.noise2(x, y)))
                y += 0.37
            }
            x += 0.37
        }
        assertTrue(maxAbs <= 1.5, "maxAbs=$maxAbs")
        // Continuity: nearby points have nearby values.
        val a = noise.noise2(1.0, 1.0)
        val b = noise.noise2(1.001, 1.0)
        assertTrue(abs(a - b) < 0.01)
        assertTrue(abs(noise.fbm2(0.3, 0.7, octaves = 4)) <= 1.5)
        assertTrue(noise.ridged2(0.3, 0.7) >= 0.0)
    }

    @Test
    fun `curl field is divergence free numerically`() {
        val field = Fields.curl(GradientNoise(11L), scale = 0.01, strength = 100.0, octaves = 2)
        val eps = 5.0
        val center = Vec2(100.0, 100.0)
        val dFxDx =
            (
                field.sample(center + Vec2(eps, 0.0), 0.0).x -
                    field.sample(center - Vec2(eps, 0.0), 0.0).x
            ) / (2 * eps)
        val dFyDy =
            (
                field.sample(center + Vec2(0.0, eps), 0.0).y -
                    field.sample(center - Vec2(0.0, eps), 0.0).y
            ) / (2 * eps)
        val divergence = dFxDx + dFyDy
        val gradientScale = abs(dFxDx) + abs(dFyDy)
        assertTrue(
            abs(divergence) < 0.15 * gradientScale + 0.01,
            "divergence=$divergence gradientScale=$gradientScale",
        )
    }

    @Test
    fun `analytic fields`() {
        val vortex = Fields.vortex(Vec2.ZERO, strength = 10.0)
        val at = vortex.sample(Vec2(1.0, 0.0), 0.0)
        assertTrue(at.y > 0.0 && abs(at.x) < 1e-9)
        val attractor = Fields.attractor(Vec2.ZERO, strength = 100.0)
        assertTrue(attractor.sample(Vec2(10.0, 0.0), 0.0).x < 0.0)
        val sum = Fields.sum(Fields.uniform(Vec2(1.0, 0.0)), Fields.gravity(9.81))
        assertEquals(Vec2(1.0, 9.81), sum.sample(Vec2.ZERO, 0.0))
    }
}

class SdfTest {
    @Test
    fun `circle box segment distances`() {
        val circle = Sdf2D.circle(Vec2.ZERO, 10.0)
        assertEquals(-10.0, circle.distance(Vec2.ZERO), 1e-9)
        assertEquals(0.0, circle.distance(Vec2(10.0, 0.0)), 1e-9)
        assertEquals(5.0, circle.distance(Vec2(15.0, 0.0)), 1e-9)

        val box = Sdf2D.box(Vec2.ZERO, Vec2(10.0, 5.0))
        assertEquals(-5.0, box.distance(Vec2.ZERO), 1e-9)
        assertEquals(3.0, box.distance(Vec2(13.0, 0.0)), 1e-9)
        assertEquals(5.0, box.distance(Vec2(13.0, 9.0)), 1e-9) // 3-4-5 corner

        val segment = Sdf2D.segment(Vec2(0.0, 0.0), Vec2(10.0, 0.0), 2.0)
        assertEquals(1.0, segment.distance(Vec2(5.0, 3.0)), 1e-9)
        assertEquals(-2.0, segment.distance(Vec2(5.0, 0.0)), 1e-9)
    }

    @Test
    fun `csg operations`() {
        val a = Sdf2D.circle(Vec2(0.0, 0.0), 10.0)
        val b = Sdf2D.circle(Vec2(10.0, 0.0), 10.0)
        assertTrue(Sdf2D.union(a, b).distance(Vec2(10.0, 0.0)) < 0.0)
        assertTrue(Sdf2D.intersect(a, b).distance(Vec2(-5.0, 0.0)) > 0.0)
        assertTrue(Sdf2D.subtract(a, b).distance(Vec2(10.0, 0.0)) > 0.0)
        // Smooth union bulges: midpoint distance smaller than plain union.
        val plain = Sdf2D.union(a, b).distance(Vec2(5.0, 9.0))
        val smooth = Sdf2D.smoothUnion(a, b, 8.0).distance(Vec2(5.0, 9.0))
        assertTrue(smooth < plain)
        assertEquals(
            a.distance(Vec2(20.0, 0.0)) - 5.0,
            Sdf2D.offset(a, 5.0).distance(Vec2(20.0, 0.0)),
            1e-9,
        )
    }

    @Test
    fun `normal and raymarch`() {
        val circle = Sdf2D.circle(Vec2(50.0, 0.0), 10.0)
        val normal = Sdf2D.normal(circle, Vec2(60.0, 0.0))
        assertEquals(1.0, normal.x, 1e-3)
        assertEquals(0.0, normal.y, 1e-3)
        val hit = Sdf2D.raymarch(circle, Vec2.ZERO, Vec2(1.0, 0.0))
        assertNotNull(hit)
        assertEquals(40.0, hit!!, 1e-2)
        assertNull(Sdf2D.raymarch(circle, Vec2.ZERO, Vec2(0.0, 1.0)))
    }

    @Test
    fun `polygon star triangle signs`() {
        val hexagon = Sdf2D.regularPolygon(Vec2.ZERO, 10.0, 6)
        assertTrue(hexagon.distance(Vec2.ZERO) < 0.0)
        assertTrue(hexagon.distance(Vec2(20.0, 0.0)) > 0.0)
        val star = Sdf2D.star(Vec2.ZERO, 10.0, 5, 0.5)
        assertTrue(star.distance(Vec2.ZERO) < 0.0)
        assertTrue(star.distance(Vec2(20.0, 0.0)) > 0.0)
        val triangle =
            Sdf2D.triangle(
                Vec2(0.0, 0.0),
                Vec2(10.0, 0.0),
                Vec2(0.0, 10.0),
            )
        assertTrue(triangle.distance(Vec2(1.0, 1.0)) < 0.0)
        assertTrue(triangle.distance(Vec2(9.0, 9.0)) > 0.0)
    }

    @Test
    fun `sdf3 primitives and raymarch`() {
        val sphere = Sdf3D.sphere(Vec3(0.0, 0.0, 50.0), 10.0)
        assertEquals(-10.0, sphere.distance(Vec3(0.0, 0.0, 50.0)), 1e-9)
        val hit = Sdf3D.raymarch(sphere, Vec3.ZERO, Vec3.UNIT_Z)
        assertNotNull(hit)
        assertEquals(40.0, hit!!, 1e-2)
        val torus = Sdf3D.torus(Vec3.ZERO, 10.0, 3.0)
        assertEquals(-3.0, torus.distance(Vec3(10.0, 0.0, 0.0)), 1e-9)
        val box = Sdf3D.box(Vec3.ZERO, Vec3(1.0, 2.0, 3.0))
        assertEquals(-1.0, box.distance(Vec3.ZERO), 1e-9)
        val normal = Sdf3D.normal(sphere, Vec3(0.0, 0.0, 60.0))
        assertEquals(1.0, normal.z, 1e-3)
    }
}

class XpbdTest {
    @Test
    fun `free fall under gravity`() {
        val solver = XpbdSolver(substeps = 10, gravity = Vec2(0.0, 10.0))
        val p = solver.addParticle(Vec2.ZERO)
        repeat(60) { solver.step(1.0 / 60.0) }
        // y = 0.5 * g * t^2 = 5 after 1s (semi-implicit: close).
        assertEquals(5.0, solver.position(p).y, 0.2)
        assertEquals(10.0, solver.velocity(p).y, 0.2)
    }

    @Test
    fun `distance constraint keeps rest length`() {
        val solver = XpbdSolver(substeps = 20, gravity = Vec2(0.0, 9.81))
        val anchor = solver.addParticle(Vec2.ZERO, mass = 0.0)
        val bob = solver.addParticle(Vec2(10.0, 0.0))
        solver.addDistance(anchor, bob, restLength = 10.0)
        repeat(120) { solver.step(1.0 / 60.0) }
        assertEquals(10.0, solver.position(bob).length, 0.05)
        assertTrue(solver.maxConstraintError() < 0.05)
        // Pendulum swings down.
        assertTrue(solver.position(bob).y > 0.0)
    }

    @Test
    fun `compliant constraint stretches more than rigid`() {
        fun stretch(compliance: Double): Double {
            val solver = XpbdSolver(substeps = 10, gravity = Vec2(0.0, 100.0))
            val anchor = solver.addParticle(Vec2.ZERO, mass = 0.0)
            val bob = solver.addParticle(Vec2(0.0, 10.0))
            solver.addDistance(anchor, bob, restLength = 10.0, compliance = compliance)
            repeat(240) { solver.step(1.0 / 60.0) }
            return solver.position(bob).length - 10.0
        }
        assertTrue(stretch(0.01) > stretch(0.0) + 0.1)
    }

    @Test
    fun `rope hangs and cloth settles`() {
        val solver = XpbdSolver(substeps = 20, damping = 0.5)
        val rope =
            XpbdSolver.rope(
                solver,
                Vec2.ZERO,
                Vec2(1.0, 0.0),
                segmentLength = 5.0,
                segments = 10,
            )
        repeat(600) { solver.step(1.0 / 60.0) }
        val end = solver.position(rope.last())
        assertTrue(end.y > 40.0, "end=$end")
        assertTrue(solver.maxConstraintError() < 0.5)

        val clothSolver = XpbdSolver(substeps = 10)
        XpbdSolver.cloth(clothSolver, Vec2.ZERO, 8, 8, spacing = 5.0)
        repeat(120) { clothSolver.step(1.0 / 60.0) }
        assertTrue(clothSolver.maxConstraintError() < 1.0)
        assertTrue(clothSolver.kineticEnergy() >= 0.0)
    }

    @Test
    fun `colliders keep particles out`() {
        val solver = XpbdSolver(substeps = 10, gravity = Vec2(0.0, 100.0))
        solver.addCollider(Collider.Plane(Vec2(0.0, -1.0), -100.0)) // floor y<=100
        val p = solver.addParticle(Vec2(0.0, 0.0), radius = 5.0)
        repeat(240) { solver.step(1.0 / 60.0) }
        assertEquals(95.0, solver.position(p).y, 0.5)

        val circleSolver = XpbdSolver(substeps = 10, gravity = Vec2.ZERO)
        circleSolver.addCollider(Collider.Circle(Vec2.ZERO, 50.0))
        val q = circleSolver.addParticle(Vec2(10.0, 0.0), radius = 5.0)
        circleSolver.step(1.0 / 60.0)
        assertTrue(circleSolver.position(q).length >= 55.0 - 1e-9)
    }

    @Test
    fun `self collision separates overlapping particles`() {
        val solver = XpbdSolver(gravity = Vec2.ZERO)
        val a = solver.addParticle(Vec2(0.0, 0.0), radius = 10.0)
        val b = solver.addParticle(Vec2(10.0, 0.0), radius = 10.0)
        val resolved = solver.solveSelfCollisions()
        assertEquals(1, resolved)
        assertEquals(20.0, solver.position(a).distanceTo(solver.position(b)), 1e-9)
    }

    @Test
    fun `deterministic and snapshot restore`() {
        fun build(): XpbdSolver {
            val solver = XpbdSolver(substeps = 10)
            XpbdSolver.rope(solver, Vec2.ZERO, Vec2(1.0, 0.2), 5.0, 8)
            return solver
        }
        val a = build()
        val b = build()
        repeat(100) {
            a.step(1.0 / 60.0)
            b.step(1.0 / 60.0)
        }
        assertEquals(a.snapshot().stateHash(), b.snapshot().stateHash())
        val snapshot = a.snapshot()
        repeat(50) { a.step(1.0 / 60.0) }
        val expected = a.snapshot().stateHash()
        a.restore(snapshot)
        repeat(50) { a.step(1.0 / 60.0) }
        assertEquals(expected, a.snapshot().stateHash())
    }
}

class BoidsTest {
    @Test
    fun `spatial hash radius query`() {
        val hash = SpatialHash(10.0)
        val points =
            listOf(
                Vec2(0.0, 0.0),
                Vec2(5.0, 0.0),
                Vec2(50.0, 50.0),
                Vec2(-5.0, 0.0),
            )
        hash.rebuild(points)
        assertEquals(listOf(0, 1, 3), hash.queryRadius(Vec2.ZERO, 10.0))
        assertEquals(1, hash.nearest(Vec2(4.0, 0.0), 10.0, exclude = 0))
    }

    @Test
    fun `flock stays in speed range and polarizes`() {
        val flock =
            BoidFlock(
                BoidParams(perceptionRadius = 60.0, maxSpeed = 100.0, minSpeed = 50.0),
                seed = 42L,
            )
        flock.spawn(60, Vec2(0.0, 0.0), Vec2(400.0, 400.0))
        repeat(300) {
            flock.step(
                1.0 / 60.0,
                boundsMin = Vec2(0.0, 0.0),
                boundsMax = Vec2(400.0, 400.0),
            )
        }
        assertTrue(flock.meanSpeed() in 49.0..101.0)
        assertTrue(flock.polarization() > 0.5, "polarization=${flock.polarization()}")
        assertTrue(minPairwiseDistance(flock.positionsSnapshot()) > 0.0)
    }

    @Test
    fun `goal seeking moves centroid toward goal`() {
        val flock = BoidFlock(seed = 1L)
        flock.spawn(20, Vec2(0.0, 0.0), Vec2(50.0, 50.0))
        val before = flock.centroid().distanceTo(Vec2(500.0, 500.0))
        repeat(240) { flock.step(1.0 / 60.0, goal = Vec2(500.0, 500.0)) }
        val after = flock.centroid().distanceTo(Vec2(500.0, 500.0))
        assertTrue(after < before - 100.0, "before=$before after=$after")
    }

    @Test
    fun `flock deterministic`() {
        fun build(): BoidFlock {
            val flock = BoidFlock(seed = 9L)
            flock.spawn(30, Vec2.ZERO, Vec2(200.0, 200.0))
            return flock
        }
        val a = build()
        val b = build()
        repeat(100) {
            a.step(1.0 / 60.0)
            b.step(1.0 / 60.0)
        }
        assertEquals(a.positionsSnapshot(), b.positionsSnapshot())
    }
}

class ParticleSimTest {
    private fun sim(seed: Long = 42L): ParticleSim {
        val sim =
            ParticleSim(
                ParticleSimConfig(gravity = Vec2(0.0, 50.0), drag = 0.1),
                seed = seed,
            )
        sim.addEmitter(
            Emitter(
                position = Vec2(100.0, 0.0),
                shape = EmitterShape.Disk(10.0),
                ratePerSecond = 120.0,
                initialVelocity = Vec2(0.0, 20.0),
                velocitySpread = 0.3,
                lifetimeSeconds = 2.0,
                lifetimeJitter = 0.2,
            ),
        )
        sim.setField(Fields.curl(GradientNoise(1L), scale = 0.01, strength = 30.0))
        return sim
    }

    @Test
    fun `emission rate and lifetime culling`() {
        val sim = sim()
        sim.stepMany(60, 1.0 / 60.0) // 1 second
        assertEquals(120L, sim.totalEmitted)
        assertTrue(sim.particleCount in 100..120)
        sim.stepMany(600, 1.0 / 60.0) // 10 more seconds: steady state
        assertTrue(sim.particleCount in 150..300, "count=${sim.particleCount}")
    }

    @Test
    fun `deterministic hash and seed sensitivity`() {
        val a = sim()
        val b = sim()
        a.stepMany(120, 1.0 / 60.0)
        b.stepMany(120, 1.0 / 60.0)
        assertEquals(a.stateHash(), b.stateHash())
        val c = sim(seed = 43L)
        c.stepMany(120, 1.0 / 60.0)
        assertTrue(a.stateHash() != c.stateHash())
    }

    @Test
    fun `snapshot restore continues identically`() {
        val sim = sim()
        sim.stepMany(90, 1.0 / 60.0)
        val snapshot = sim.snapshot()
        sim.stepMany(60, 1.0 / 60.0)
        val expected = sim.stateHash()
        sim.restore(snapshot)
        sim.stepMany(60, 1.0 / 60.0)
        assertEquals(expected, sim.stateHash())
    }

    @Test
    fun `bounds bounce wrap kill`() {
        fun bounded(mode: BoundsMode): ParticleSim {
            val sim =
                ParticleSim(
                    ParticleSimConfig(
                        gravity = Vec2.ZERO,
                        boundsMin = Vec2.ZERO,
                        boundsMax = Vec2(100.0, 100.0),
                        boundsMode = mode,
                        restitution = 1.0,
                    ),
                )
            sim.addParticle(
                Particle(Vec2(95.0, 50.0), Vec2(600.0, 0.0), lifetime = 10.0),
            )
            return sim
        }
        val bounce = bounded(BoundsMode.BOUNCE)
        bounce.step(1.0 / 60.0)
        val bounced = bounce.particlesSnapshot().single()
        assertTrue(bounced.position.x <= 100.0)
        assertTrue(bounced.velocity.x < 0.0)

        val wrap = bounded(BoundsMode.WRAP)
        wrap.step(1.0 / 60.0)
        assertTrue(
            wrap
                .particlesSnapshot()
                .single()
                .position.x < 20.0,
        )

        val kill = bounded(BoundsMode.KILL)
        kill.step(1.0 / 60.0)
        assertEquals(0, kill.particleCount)
    }

    @Test
    fun `checkpoint ring seek matches straight simulation`() {
        val dt = 1.0 / 60.0
        val reference = sim()
        reference.stepMany(200, dt)
        val expectedHash = reference.stateHash()

        val seeker = sim()
        val ring = CheckpointRing(gopSize = 30L, maxCheckpoints = 16)
        ring.maybeStore(0L, seeker.snapshot(), force = true)
        var frame = 0L
        // Simulate to 90 storing checkpoints, then seek around.
        while (frame < 90L) {
            seeker.step(dt)
            frame++
            ring.maybeStore(frame, seeker.snapshot())
        }
        assertEquals(listOf(0L, 30L, 60L, 90L), ring.checkpointFrames())
        // Seek backwards to 45: restore 30, resim 15.
        val resim = ring.seek(seeker, frame, 45L, dt)
        assertEquals(15L, resim)
        frame = 45L
        // Seek forward to 200.
        ring.seek(seeker, frame, 200L, dt)
        assertEquals(expectedHash, seeker.stateHash())
        assertTrue(ring.resimSteps(205L)!! <= 30L)
    }

    @Test
    fun `checkpoint ring evicts oldest and invalidates`() {
        val ring = CheckpointRing(gopSize = 10L, maxCheckpoints = 3)
        val sim = sim()
        for (frame in listOf(0L, 10L, 20L, 30L, 40L)) {
            ring.maybeStore(frame, sim.snapshot(), force = true)
        }
        assertEquals(listOf(20L, 30L, 40L), ring.checkpointFrames())
        assertEquals(1, ring.invalidateAfter(30L))
        assertEquals(listOf(20L, 30L), ring.checkpointFrames())
        assertFalse(ring.maybeStore(35L, sim.snapshot()))
        assertTrue(ring.isCheckpointFrame(40L))
    }

    @Test
    fun `life curves`() {
        assertEquals(0.0, LifeCurves.fadeInOut(0.0), 1e-9)
        assertEquals(1.0, LifeCurves.fadeInOut(0.5), 1e-9)
        assertEquals(0.0, LifeCurves.fadeInOut(1.0), 1e-9)
        assertEquals(1.0, LifeCurves.growShrink(0.5), 1e-9)
        assertTrue(LifeCurves.decay(1.0) < LifeCurves.decay(0.0))
    }
}
