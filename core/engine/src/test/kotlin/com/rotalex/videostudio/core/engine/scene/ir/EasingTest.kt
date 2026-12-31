package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import kotlin.math.abs

class EasingTest {
    companion object {
        @JvmStatic
        fun allEasings(): List<Easing> =
            buildList {
                add(Easing.Linear)
                add(Easing.Hold)
                add(Easing.SmoothStep)
                add(Easing.SmootherStep)
                for (f in Easing.Family.entries) {
                    for (d in Easing.Direction.entries) {
                        add(Easing.Standard(f, d))
                    }
                }
                add(Easing.CubicBezier.CSS_EASE)
                add(Easing.CubicBezier.CSS_EASE_IN_OUT)
                add(Easing.CubicBezier(0.34, 1.56, 0.64, 1.0))
                add(Easing.Steps(4))
                add(Easing.Steps(4, Easing.Jump.START))
                add(Easing.Steps(4, Easing.Jump.BOTH))
                add(Easing.Steps(4, Easing.Jump.NONE))
            }
    }

    @ParameterizedTest
    @MethodSource("allEasings")
    fun `extremos exactos`(e: Easing) {
        if (e is Easing.Steps && e.jump == Easing.Jump.START) {
            assertTrue(e.apply(0.0) > 0.0, "jump-start salta al inicio")
        } else if (e is Easing.Steps && e.jump == Easing.Jump.BOTH) {
            assertTrue(e.apply(0.0) > 0.0)
        } else {
            assertEquals(0.0, e.apply(0.0), 1e-12, e.canonicalName)
        }
        assertEquals(1.0, e.apply(1.0), 1e-12, e.canonicalName)
    }

    @ParameterizedTest
    @MethodSource("allEasings")
    fun `clamp fuera de rango`(e: Easing) {
        assertEquals(e.apply(0.0), e.apply(-0.5), 1e-12, e.canonicalName)
        assertEquals(1.0, e.apply(1.5), 1e-12, e.canonicalName)
    }

    @ParameterizedTest
    @MethodSource("allEasings")
    fun `nombre canonico parsea de vuelta`(e: Easing) {
        val parsed = Easing.parse(e.canonicalName)
        assertNotNull(parsed, e.canonicalName)
        for (t in listOf(0.0, 0.13, 0.5, 0.87, 1.0)) {
            assertEquals(e.apply(t), parsed!!.apply(t), 1e-9, "${e.canonicalName} en $t")
        }
    }

    @Test fun `linear es identidad`() {
        assertEquals(0.37, Easing.Linear.apply(0.37), 1e-12)
    }

    @Test fun `hold mantiene hasta el final`() {
        assertEquals(0.0, Easing.Hold.apply(0.999), 0.0)
        assertEquals(1.0, Easing.Hold.apply(1.0), 0.0)
    }

    @Test fun `smoothstep simetrico y suave`() {
        assertEquals(0.5, Easing.SmoothStep.apply(0.5), 1e-12)
        for (t in listOf(0.1, 0.25, 0.4)) {
            assertEquals(1.0, Easing.SmoothStep.apply(t) + Easing.SmoothStep.apply(1 - t), 1e-12)
        }
        assertTrue(Easing.SmoothStep.isMonotonic())
        assertEquals(0.0, Easing.SmoothStep.derivative(0.0), 1e-4)
    }

    @Test fun `ease in arranca lento, out termina lento`() {
        assertTrue(Easing.EASE_IN.apply(0.5) < 0.5)
        assertTrue(Easing.EASE_OUT.apply(0.5) > 0.5)
        assertEquals(0.5, Easing.EASE_IN_OUT.apply(0.5), 1e-9)
    }

    @Test fun `back sobrepasa el destino`() {
        val back = Easing.Standard(Easing.Family.BACK, Easing.Direction.OUT)
        val max = (0..100).maxOf { back.apply(it / 100.0) }
        assertTrue(max > 1.05, "max=$max")
        assertFalse(back.isMonotonic())
    }

    @Test fun `bounce llega a 1 y rebota`() {
        val b = Easing.Standard(Easing.Family.BOUNCE, Easing.Direction.OUT)
        assertEquals(1.0, b.apply(1.0), 1e-12)
        assertTrue(b.apply(0.5) > 0.7)
        assertFalse(b.isMonotonic())
    }

    @Test fun `bezier identidad con control diagonal`() {
        val id = Easing.CubicBezier(0.0, 0.0, 1.0, 1.0)
        for (t in listOf(0.1, 0.3, 0.5, 0.9)) {
            assertEquals(t, id.apply(t), 1e-6)
        }
    }

    @Test fun `bezier css ease conocido`() {
        // cubic-bezier(0.25,0.1,0.25,1) en 0.5 ≈ 0.8024 (valor de referencia CSS)
        assertEquals(0.8024, Easing.CubicBezier.CSS_EASE.apply(0.5), 1e-3)
    }

    @Test fun `bezier rechaza x fuera de rango`() {
        assertThrows(IllegalArgumentException::class.java) {
            Easing.CubicBezier(-0.1, 0.0, 1.0, 1.0)
        }
        assertNull(Easing.parse("cubic-bezier(2,0,1,1)"))
    }

    @Test fun `steps end cuantiza`() {
        val s = Easing.Steps(4)
        assertEquals(0.0, s.apply(0.0), 0.0)
        assertEquals(0.0, s.apply(0.24), 0.0)
        assertEquals(0.25, s.apply(0.25), 0.0)
        assertEquals(0.75, s.apply(0.99), 0.0)
        assertEquals(1.0, s.apply(1.0), 0.0)
    }

    @Test fun `steps start salta primero`() {
        val s = Easing.Steps(4, Easing.Jump.START)
        assertEquals(0.25, s.apply(0.0), 0.0)
        assertEquals(1.0, s.apply(0.99), 0.0)
    }

    @Test fun `parse rechaza desconocidos`() {
        assertNull(Easing.parse("ease-inventado"))
        assertNull(Easing.parse(""))
        assertNull(Easing.parse("steps(0)"))
        assertNull(Easing.parse("steps(1,none)"))
    }

    @Test fun `derivada de linear es 1`() {
        assertEquals(1.0, Easing.Linear.derivative(0.5), 1e-4)
    }

    @Test fun `expo in es muy lento al inicio`() {
        val e = Easing.Standard(Easing.Family.EXPO, Easing.Direction.IN)
        assertTrue(e.apply(0.5) < 0.04)
        assertTrue(abs(e.apply(0.9) - 0.5) < 0.01)
    }
}
