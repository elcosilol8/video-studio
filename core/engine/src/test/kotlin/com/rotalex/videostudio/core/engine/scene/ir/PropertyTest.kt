package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PropertyTest {
    @Test fun `constante ignora el frame`() {
        val p = Property.scalarConstant(3.5)
        assertEquals(3.5, p.at(Frame(-100)), 0.0)
        assertEquals(3.5, p.at(Frame(9999)), 0.0)
        assertFalse(p.isAnimated)
        assertNull(p.keyframeRange)
    }

    @Test fun `interpolacion lineal entre keyframes`() {
        val p = scalarProperty(0 to 0.0, 10 to 100.0)
        assertEquals(0.0, p.at(Frame(0)), 1e-12)
        assertEquals(50.0, p.at(Frame(5)), 1e-12)
        assertEquals(100.0, p.at(Frame(10)), 1e-12)
        assertTrue(p.isAnimated)
    }

    @Test fun `clamp fuera de rango por defecto`() {
        val p = scalarProperty(10 to 1.0, 20 to 2.0)
        assertEquals(1.0, p.at(Frame(0)), 0.0)
        assertEquals(2.0, p.at(Frame(100)), 0.0)
    }

    @Test fun `easing por segmento`() {
        val p =
            Property.scalarKeys(
                listOf(
                    Keyframe(Frame(0), 0.0, Easing.EASE_IN),
                    Keyframe(Frame(10), 1.0, Easing.Linear),
                    Keyframe(Frame(20), 2.0),
                ),
            )
        assertTrue(p.at(Frame(5)) < 0.5, "ease-in arranca lento")
        assertEquals(1.5, p.at(Frame(15)), 1e-12, "segundo segmento lineal")
    }

    @Test fun `hold no interpola`() {
        val p =
            scalarKeys {
                hold(0, 1.0)
                key(10, 2.0)
            }
        assertEquals(1.0, p.at(Frame(9)), 0.0)
        assertEquals(2.0, p.at(Frame(10)), 0.0)
    }

    @Test fun `keyframes desordenados se ordenan`() {
        val p = scalarProperty(20 to 2.0, 0 to 0.0, 10 to 1.0)
        assertEquals(0.5, p.at(Frame(5)), 1e-12)
        assertEquals(FrameRange(Frame(0), Frame(21)), p.keyframeRange)
    }

    @Test fun `keyframes duplicados rechazados`() {
        assertThrows(IllegalArgumentException::class.java) {
            scalarProperty(0 to 1.0, 0 to 2.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Property.scalarKeys(emptyList())
        }
    }

    @Test fun `loop repite el rango`() {
        val p = scalarProperty(0 to 0.0, 10 to 10.0, extrapolation = Extrapolation.LOOP)
        assertEquals(0.0, p.at(Frame(10)), 1e-12)
        assertEquals(5.0, p.at(Frame(15)), 1e-12)
        assertEquals(5.0, p.at(Frame(-5)), 1e-12)
        assertEquals(5.0, p.at(Frame(105)), 1e-12)
    }

    @Test fun `ping pong espeja`() {
        val p = scalarProperty(0 to 0.0, 10 to 10.0, extrapolation = Extrapolation.PING_PONG)
        assertEquals(10.0, p.at(Frame(10)), 1e-12)
        assertEquals(5.0, p.at(Frame(15)), 1e-12)
        assertEquals(0.0, p.at(Frame(20)), 1e-12)
        assertEquals(5.0, p.at(Frame(25)), 1e-12)
        assertEquals(5.0, p.at(Frame(-5)), 1e-12)
    }

    @Test fun `extrapolacion lineal extiende pendiente`() {
        val p = scalarProperty(0 to 0.0, 10 to 10.0, extrapolation = Extrapolation.LINEAR)
        assertEquals(20.0, p.at(Frame(20)), 1e-12)
        assertEquals(-10.0, p.at(Frame(-10)), 1e-12)
    }

    @Test fun `un solo keyframe es constante`() {
        val p = scalarProperty(5 to 7.0)
        assertEquals(7.0, p.at(Frame(0)), 0.0)
        assertEquals(7.0, p.at(Frame(100)), 0.0)
        assertFalse(p.isAnimated)
    }

    @Test fun `vec2 y color interpolan por canal`() {
        val v =
            Property.vec2Keys(
                listOf(
                    Keyframe(Frame(0), Value.Vec2(0.0, 10.0)),
                    Keyframe(Frame(10), Value.Vec2(10.0, 0.0)),
                ),
            )
        assertEquals(Value.Vec2(5.0, 5.0), v.at(Frame(5)))
        val c =
            Property.colorKeys(
                listOf(
                    Keyframe(Frame(0), Value.Color.BLACK),
                    Keyframe(Frame(10), Value.Color.WHITE),
                ),
            )
        val mid = c.at(Frame(5))
        assertEquals(0.5, mid.r, 1e-12)
        assertEquals(1.0, mid.a, 1e-12)
    }

    @Test fun `texto y bool son hold`() {
        val t =
            Property.textKeys(
                listOf(Keyframe(Frame(0), "hola"), Keyframe(Frame(10), "chau")),
            )
        assertEquals("hola", t.at(Frame(9)))
        assertEquals("chau", t.at(Frame(10)))
        assertEquals("hola", t.at(Frame(-5)))
        val b =
            Property.boolKeys(
                listOf(Keyframe(Frame(0), false), Keyframe(Frame(5), true)),
            )
        assertFalse(b.at(Frame(4)))
        assertTrue(b.at(Frame(5)))
    }

    @Test fun `valueKeys rechaza tipos mezclados`() {
        assertThrows(IllegalArgumentException::class.java) {
            Property.valueKeys(
                listOf(
                    Keyframe(Frame(0), Value.Scalar(1.0) as Value),
                    Keyframe(Frame(10), Value.Text("x") as Value),
                ),
            )
        }
    }

    @Test fun `expresion como propiedad`() {
        val p = Property.expression("frame * 2 + 1")
        assertEquals(21.0, p.at(Frame(10)), 1e-12)
        assertTrue(p.isAnimated)
        val q = Property.expression("pi")
        assertFalse(q.isAnimated)
    }

    @Test fun `sample y velocidad y monotonia`() {
        val p = scalarProperty(0 to 0.0, 10 to 10.0)
        assertEquals(listOf(0.0, 1.0, 2.0), p.sample(FrameRange.of(0, 3)))
        assertEquals(1.0, p.velocityAt(Frame(5)), 1e-12)
        assertTrue(p.isMonotonicIn(FrameRange.of(0, 11)))
        val down = scalarProperty(0 to 10.0, 10 to 0.0)
        assertFalse(down.isMonotonicIn(FrameRange.of(0, 11)))
    }

    @Test fun `combine map clamp`() {
        val a = scalarProperty(0 to 0.0, 10 to 10.0)
        val b = Property.scalarConstant(5.0)
        assertEquals(10.0, a.combine(b) { x, y -> x + y }.at(Frame(5)), 1e-12)
        assertEquals(10.0, a.mapScalar({ it * 2 }, "doble").at(Frame(5)), 1e-12)
        assertEquals(3.0, a.clamped(0.0, 3.0).at(Frame(10)), 1e-12)
    }

    @Test fun `shifted y timeScaled`() {
        val p = scalarProperty(0 to 0.0, 10 to 10.0)
        assertEquals(0.0, p.shifted(5).at(Frame(5)), 1e-12)
        assertEquals(5.0, p.shifted(5).at(Frame(10)), 1e-12)
        assertEquals(FrameRange(Frame(5), Frame(16)), p.shifted(5).keyframeRange)
        assertEquals(10.0, p.timeScaled(2.0).at(Frame(5)), 1e-12)
        assertThrows(IllegalArgumentException::class.java) { p.timeScaled(0.0) }
    }

    @Test fun `canonico estable y sensible a cambios`() {
        val a = scalarProperty(0 to 0.0, 10 to 1.0)
        val b = scalarProperty(0 to 0.0, 10 to 1.0)
        val c = scalarProperty(0 to 0.0, 10 to 1.0000001)
        val d = scalarProperty(0 to 0.0, 10 to 1.0, easing = Easing.EASE_IN)
        assertEquals(a.canonical(), b.canonical())
        assertNotEquals(a.canonical(), c.canonical())
        assertNotEquals(a.canonical(), d.canonical())
    }

    @Test fun `rampa bakeada`() {
        val p = scalarKeys { ramp(0, 10, 0.0, 100.0, step = 5) }
        assertEquals(0.0, p.at(Frame(0)), 1e-12)
        assertEquals(50.0, p.at(Frame(5)), 1e-12)
        assertEquals(100.0, p.at(Frame(10)), 1e-12)
    }

    @Test fun `busqueda binaria con muchos keyframes`() {
        val keys = (0..1000 step 10).map { Keyframe(Frame(it), it.toDouble()) }
        val p = Property.scalarKeys(keys)
        for (f in listOf(0, 5, 333, 999, 1000)) {
            assertEquals(f.toDouble(), p.at(Frame(f)), 1e-9, "frame $f")
        }
    }
}
