package com.rotalex.videostudio.core.engine.signals

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class SignalsTest {
    @Test
    fun `quantity arithmetic enforces units`() {
        val a = Quantity(10.0, SignalUnit.PIXELS)
        val b = Quantity(5.0, SignalUnit.PIXELS)
        assertEquals(Quantity(15.0, SignalUnit.PIXELS), a + b)
        assertEquals(Quantity(5.0, SignalUnit.PIXELS), a - b)
        assertEquals(Quantity(20.0, SignalUnit.PIXELS), a * 2.0)
        assertThrows(IllegalArgumentException::class.java) {
            a + Quantity(1.0, SignalUnit.DEGREES)
        }
        // Unitless adopts the other unit.
        assertEquals(SignalUnit.PIXELS, (a + Quantity(1.0)).unit)
        assertEquals(1500.0, Quantity(1.5, SignalUnit.SECONDS).convertTo(SignalUnit.MILLISECONDS).value)
        assertEquals(0.5, Quantity(50.0, SignalUnit.PERCENT).convertTo(SignalUnit.RATIO).value)
        assertThrows(IllegalArgumentException::class.java) {
            a.convertTo(SignalUnit.HERTZ)
        }
    }

    @Test
    fun `basic signal shapes`() {
        assertEquals(3.0, Signals.constant(3.0).sample(99.0).value)
        val ramp = Signals.ramp(0.0, 10.0, 0.0, 2.0)
        assertEquals(0.0, ramp.sample(-1.0).value)
        assertEquals(5.0, ramp.sample(1.0).value)
        assertEquals(10.0, ramp.sample(5.0).value)
        val sine = Signals.sine(amplitude = 2.0, frequencyHz = 1.0, offset = 1.0)
        assertEquals(1.0, sine.sample(0.0).value, 1e-9)
        assertEquals(3.0, sine.sample(0.25).value, 1e-9)
        val square = Signals.square(0.0, 1.0, frequencyHz = 2.0, dutyCycle = 0.5)
        assertEquals(1.0, square.sample(0.1).value)
        assertEquals(0.0, square.sample(0.4).value)
        val triangle = Signals.triangle(0.0, 10.0, frequencyHz = 1.0)
        assertEquals(5.0, triangle.sample(0.25).value, 1e-9)
        assertEquals(10.0, triangle.sample(0.5).value, 1e-9)
    }

    @Test
    fun `signal combinators`() {
        val a = Signals.constant(4.0, SignalUnit.PIXELS)
        val b = Signals.constant(6.0, SignalUnit.PIXELS)
        assertEquals(10.0, Signals.add(a, b).sample(0.0).value)
        assertEquals(-2.0, Signals.subtract(a, b).sample(0.0).value)
        assertEquals(4.0, Signals.minOf(a, b).sample(0.0).value)
        assertEquals(6.0, Signals.maxOf(a, b).sample(0.0).value)
        assertEquals(5.0, Signals.clamp(Signals.constant(9.0), 0.0, 5.0).sample(0.0).value)
        assertEquals(3.0, Signals.abs(Signals.constant(-3.0)).sample(0.0).value)
        val delayed = Signals.delay(Signals.ramp(0.0, 10.0, 0.0, 1.0), 0.5)
        assertEquals(0.0, delayed.sample(0.5).value)
        assertEquals(5.0, delayed.sample(1.0).value)
        val looped = Signals.loop(Signals.ramp(0.0, 10.0, 0.0, 1.0), 1.0)
        assertEquals(looped.sample(0.25).value, looped.sample(2.25).value, 1e-9)
        val mixed = Signals.mix(a, b, Signals.constant(0.5))
        assertEquals(5.0, mixed.sample(0.0).value)
        assertEquals(SignalUnit.PIXELS, mixed.sample(0.0).unit)
    }

    @Test
    fun `derivative and smoothing and statistics`() {
        val ramp = Signals.ramp(0.0, 100.0, 0.0, 10.0, SignalUnit.PIXELS)
        val velocity = Signals.derivative(ramp)
        assertEquals(10.0, velocity.sample(5.0).value, 0.01)
        assertEquals(SignalUnit.PIXELS_PER_SECOND, velocity.sample(5.0).unit)
        val smoothed = Signals.smooth(Signals.square(0.0, 1.0, 1.0), windowSec = 0.4)
        val midValue = smoothed.sample(0.5).value
        assertTrue(midValue in 0.1..0.9, "smoothed edge $midValue")
        val sine = Signals.sine(1.0, 1.0)
        assertEquals(0.7071, Signals.rms(sine, 0.0, 1.0, 0.001), 0.01)
        assertEquals(1.0, Signals.peak(sine, 0.0, 1.0, 0.001), 0.01)
        val (min, max) = Signals.rangeOf(sine, 0.0, 1.0, 0.001)
        assertTrue(min < -0.99 && max > 0.99)
    }

    @Test
    fun `graph evaluates in dependency order with sharing`() {
        val graph =
            SignalGraph(
                listOf(
                    SourceNode("x", SignalUnit.PIXELS, Signals.constant(10.0, SignalUnit.PIXELS)),
                    SourceNode("y", SignalUnit.PIXELS, Signals.constant(4.0, SignalUnit.PIXELS)),
                    SignalGraphBuilder.add("sum", "x", "y", SignalUnit.PIXELS),
                    SignalGraphBuilder.scale("doubleSum", "sum", 2.0, SignalUnit.PIXELS),
                    SignalGraphBuilder.subtract("diff", "x", "y", SignalUnit.PIXELS),
                ),
            )
        val values = graph.evaluate(0.0)
        assertEquals(14.0, values.getValue("sum").value)
        assertEquals(28.0, values.getValue("doubleSum").value)
        assertEquals(6.0, values.getValue("diff").value)
        assertEquals(28.0, graph.evaluateNode("doubleSum", 0.0).value)
        assertEquals(setOf("x", "y", "sum"), graph.transitiveInputs("doubleSum"))
        assertTrue("doubleSum" in graph.dependentsOf("x"))
        assertEquals(listOf("x", "y"), graph.sources())
        assertTrue(graph.sinks().containsAll(listOf("doubleSum", "diff")))
        assertEquals(2, graph.depth())
        assertTrue(graph.validate().isEmpty(), "issues: ${graph.validate()}")
    }

    @Test
    fun `graph rejects cycles duplicates and unknown inputs`() {
        assertThrows(IllegalArgumentException::class.java) {
            SignalGraph(
                listOf(
                    DerivedNode("a", SignalUnit.UNITLESS, listOf("b")) { _, v -> v.getValue("b") },
                    DerivedNode("b", SignalUnit.UNITLESS, listOf("a")) { _, v -> v.getValue("a") },
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SignalGraph(
                listOf(
                    SourceNode("a", SignalUnit.UNITLESS, Signals.constant(1.0)),
                    SourceNode("a", SignalUnit.UNITLESS, Signals.constant(2.0)),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SignalGraph(
                listOf(DerivedNode("a", SignalUnit.UNITLESS, listOf("ghost")) { _, _ -> Quantity(0.0) }),
            )
        }
    }

    @Test
    fun `graph validation flags unit mismatch and unused source`() {
        val graph =
            SignalGraph(
                listOf(
                    SourceNode("used", SignalUnit.PIXELS, Signals.constant(1.0, SignalUnit.DEGREES)),
                    SourceNode("unused", SignalUnit.PIXELS, Signals.constant(1.0, SignalUnit.PIXELS)),
                    SignalGraphBuilder.scale("out", "used", 1.0, SignalUnit.PIXELS),
                ),
            )
        val codes = graph.validate().map { it.code }
        assertTrue("unit-mismatch" in codes)
        assertTrue("unused-source" in codes)
    }

    @Test
    fun `graph editing and fingerprint`() {
        val base =
            SignalGraph(
                listOf(SourceNode("x", SignalUnit.UNITLESS, Signals.constant(1.0))),
            )
        val extended = base.withNode(SignalGraphBuilder.scale("y", "x", 3.0, SignalUnit.UNITLESS))
        assertEquals(3.0, extended.evaluateNode("y", 0.0).value)
        assertTrue(base.structureFingerprint() != extended.structureFingerprint())
        assertEquals(
            extended.structureFingerprint(),
            extended
                .withNode(SignalGraphBuilder.scale("y", "x", 3.0, SignalUnit.UNITLESS))
                .structureFingerprint(),
        )
        assertThrows(IllegalArgumentException::class.java) { extended.withoutNode("x") }
        assertEquals(1, extended.withoutNode("y").nodesById.size)
    }

    @Test
    fun `expressions evaluate and infer units`() {
        val expr =
            Binary(
                BinaryOp.ADD,
                Variable("x"),
                Binary(BinaryOp.MULTIPLY, Literal(2.0), Variable("y")),
            )
        val units = mapOf("x" to SignalUnit.PIXELS, "y" to SignalUnit.PIXELS)
        assertEquals(SignalUnit.PIXELS, expr.inferUnit(units))
        val value =
            expr.evaluate(
                mapOf("x" to Quantity(10.0, SignalUnit.PIXELS), "y" to Quantity(3.0, SignalUnit.PIXELS)),
            )
        assertEquals(16.0, value.value)
        assertEquals(setOf("x", "y"), expr.variables())
        assertTrue(expr.render().contains("x"))
        assertThrows(IllegalArgumentException::class.java) {
            Binary(BinaryOp.ADD, Variable("x"), Variable("angle"))
                .inferUnit(mapOf("x" to SignalUnit.PIXELS, "angle" to SignalUnit.DEGREES))
        }
        val trig = Unary(UnaryFn.SIN, Literal(90.0, SignalUnit.DEGREES))
        assertEquals(1.0, trig.evaluate(emptyMap()).value, 1e-9)
        assertEquals(SignalUnit.UNITLESS, trig.inferUnit(emptyMap()))
    }

    @Test
    fun `expression simplify folds constants and identities`() {
        val folded =
            Expressions.simplify(
                Binary(BinaryOp.ADD, Binary(BinaryOp.MULTIPLY, Literal(2.0), Literal(3.0)), Variable("x")),
            )
        assertEquals("(6 + x)", folded.render())
        assertEquals("x", Expressions.simplify(Binary(BinaryOp.MULTIPLY, Variable("x"), Literal(1.0))).render())
        assertEquals("0", Expressions.simplify(Binary(BinaryOp.MULTIPLY, Variable("x"), Literal(0.0))).render())
        assertEquals("x", Expressions.simplify(Unary(UnaryFn.NEGATE, Unary(UnaryFn.NEGATE, Variable("x")))).render())
    }

    @Test
    fun `expression derivative matches numeric derivative`() {
        // f(x) = x^2 + 3x + sin(x degrees)
        val expr =
            Binary(
                BinaryOp.ADD,
                Binary(BinaryOp.POWER, Variable("x"), Literal(2.0)),
                Binary(
                    BinaryOp.ADD,
                    Binary(BinaryOp.MULTIPLY, Literal(3.0), Variable("x")),
                    Unary(UnaryFn.SIN, Variable("x")),
                ),
            )
        val derivative = Expressions.derivative(expr, "x")
        val at = 2.0
        val analytic = derivative.evaluate(mapOf("x" to Quantity(at))).value
        val h = 1e-6
        val numeric =
            (
                expr.evaluate(mapOf("x" to Quantity(at + h))).value -
                    expr.evaluate(mapOf("x" to Quantity(at - h))).value
            ) / (2 * h)
        assertEquals(numeric, analytic, 1e-4)
        // d/dx of constant and other variables is zero.
        assertEquals("0", Expressions.derivative(Literal(5.0), "x").render())
        assertEquals("0", Expressions.derivative(Variable("y"), "x").render())
        assertEquals("1", Expressions.derivative(Variable("x"), "x").render())
    }

    @Test
    fun `expression to node and signal`() {
        val expr = Binary(BinaryOp.MULTIPLY, Variable("level"), Literal(100.0, SignalUnit.PIXELS))
        val node = Expressions.toNode("offset", expr, mapOf("level" to SignalUnit.UNITLESS))
        assertEquals(SignalUnit.PIXELS, node.unit)
        assertEquals(listOf("level"), node.inputs)
        val signal = Expressions.toSignal(expr, mapOf("level" to Signals.constant(0.5)))
        assertEquals(50.0, signal.sample(0.0).value)
        assertEquals(SignalUnit.PIXELS, signal.sample(0.0).unit)
    }

    @Test
    fun `transform composition and interpolation`() {
        val parent = Transform2D(x = 100.0, y = 0.0, rotationDeg = 90.0)
        val child = Transform2D(x = 10.0, y = 0.0)
        val world = child.after(parent)
        assertEquals(100.0, world.x, 0.001)
        assertEquals(10.0, world.y, 0.001)
        assertEquals(90.0, world.rotationDeg, 0.001)
        val mid = Transform2D(rotationDeg = 350.0).lerp(Transform2D(rotationDeg = 10.0), 0.5)
        assertEquals(0.0, abs(Transform2D.normalizeDeg(mid.rotationDeg)), 0.001)
        assertEquals(20.0, Transform2D.shortestArcDeg(350.0, 10.0), 0.001)
        assertEquals(-20.0, Transform2D.shortestArcDeg(10.0, 350.0), 0.001)
    }

    @Test
    fun `constraints solve position rotation lookat bounds mirror`() {
        val initial =
            mapOf(
                "leader" to Transform2D(x = 100.0, y = 50.0, rotationDeg = 30.0),
                "follower" to Transform2D(),
                "watcher" to Transform2D(x = 0.0, y = 0.0),
                "clamped" to Transform2D(x = 999.0, y = -50.0),
                "mirror" to Transform2D(),
            )
        val solution =
            ConstraintSolver.solve(
                initial,
                listOf(
                    PositionConstraint("follower", "leader", offsetX = 20.0),
                    RotationConstraint("follower", "leader", offsetDeg = 15.0),
                    LookAtConstraint("watcher", "leader"),
                    BoundsConstraint("clamped", 0.0, 0.0, 200.0, 200.0),
                    MirrorConstraint("mirror", "leader", axisX = 200.0),
                ),
            )
        assertTrue(solution.converged)
        assertEquals(120.0, solution.transforms.getValue("follower").x, 0.001)
        assertEquals(45.0, solution.transforms.getValue("follower").rotationDeg, 0.001)
        val expectedAngle = Math.toDegrees(kotlin.math.atan2(50.0, 100.0))
        assertEquals(expectedAngle, solution.transforms.getValue("watcher").rotationDeg, 0.001)
        assertEquals(200.0, solution.transforms.getValue("clamped").x)
        assertEquals(0.0, solution.transforms.getValue("clamped").y)
        assertEquals(300.0, solution.transforms.getValue("mirror").x, 0.001)
    }

    @Test
    fun `distance constraint and two bone ik`() {
        val solution =
            ConstraintSolver.solve(
                mapOf(
                    "anchor" to Transform2D(x = 0.0, y = 0.0),
                    "satellite" to Transform2D(x = 10.0, y = 0.0),
                ),
                listOf(DistanceConstraint("satellite", "anchor", distancePx = 100.0)),
            )
        assertEquals(100.0, solution.transforms.getValue("satellite").x, 0.001)

        val (joint, end) =
            ConstraintSolver.twoBoneIk(
                rootX = 0.0,
                rootY = 0.0,
                targetX = 100.0,
                targetY = 0.0,
                lengthA = 80.0,
                lengthB = 80.0,
            )
        assertEquals(100.0, end.first, 0.001)
        val jointDistance = kotlin.math.hypot(joint.first, joint.second)
        assertEquals(80.0, jointDistance, 0.001)
        // Unreachable target clamps to full extension.
        val (_, farEnd) = ConstraintSolver.twoBoneIk(0.0, 0.0, 500.0, 0.0, 80.0, 80.0)
        assertEquals(160.0, farEnd.first, 0.001)
    }

    @Test
    fun `constraint conflicts are reported`() {
        val solution =
            ConstraintSolver.solve(
                mapOf(
                    "a" to Transform2D(x = 0.0),
                    "b" to Transform2D(x = 100.0),
                    "target" to Transform2D(),
                ),
                listOf(
                    PositionConstraint("target", "a"),
                    PositionConstraint("target", "b"),
                ),
            )
        assertTrue(solution.conflicts.isNotEmpty())
    }

    @Test
    fun `rig evaluates hierarchy controls expressions constraints`() {
        val rig =
            Rig(
                elements =
                    listOf(
                        RigElement("body", Transform2D(x = 100.0, y = 100.0)),
                        RigElement("arm", Transform2D(x = 20.0, y = 0.0), parentId = "body"),
                        RigElement("hand", Transform2D(x = 30.0, y = 0.0), parentId = "arm"),
                    ),
                controls =
                    listOf(
                        RigControl("wave", SignalUnit.DEGREES, defaultValue = 0.0, minValue = -90.0, maxValue = 90.0),
                    ),
                expressions =
                    mapOf(
                        "arm" to mapOf("rotation" to Variable("wave")),
                    ),
            )
        val rest = rig.evaluate(0.0)
        assertEquals(150.0, rest.transforms.getValue("hand").x, 0.001)
        val waved = rig.evaluate(0.0, controlValues = mapOf("wave" to 90.0))
        // Arm rotated 90 degrees: hand goes below the shoulder.
        assertEquals(120.0, waved.transforms.getValue("hand").x, 0.5)
        assertEquals(130.0, waved.transforms.getValue("hand").y, 0.5)
        assertEquals(listOf("arm", "body"), rig.ancestorsOf("hand"))
        assertTrue(rig.validateExpressions().isEmpty(), rig.validateExpressions().toString())
        // Control clamping.
        val clamped = rig.evaluate(0.0, controlValues = mapOf("wave" to 500.0))
        assertEquals(90.0, clamped.transforms.getValue("arm").rotationDeg, 0.001)
    }

    @Test
    fun `rig validation catches bad expressions and cycles`() {
        assertThrows(IllegalArgumentException::class.java) {
            Rig(
                elements =
                    listOf(
                        RigElement("a", parentId = "b"),
                        RigElement("b", parentId = "a"),
                    ),
            )
        }
        val rig =
            Rig(
                elements = listOf(RigElement("a")),
                controls = listOf(RigControl("angle", SignalUnit.DEGREES, 0.0, -90.0, 90.0)),
                expressions = mapOf("a" to mapOf("x" to Variable("angle"))),
            )
        assertTrue(rig.validateExpressions().isNotEmpty())
        assertFalse(rig.evaluate(0.0).transforms.isEmpty())
    }
}
