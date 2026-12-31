package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ExpressionTest {
    private fun eval(
        src: String,
        env: ExprEnv = ExprEnv.EMPTY,
    ): Double = ExprParser.parse(src).eval(env)

    @Test fun `aritmetica y precedencia`() {
        assertEquals(7.0, eval("1 + 2 * 3"), 1e-12)
        assertEquals(9.0, eval("(1 + 2) * 3"), 1e-12)
        assertEquals(512.0, eval("2 ^ 3 ^ 2"), 1e-9, "^ asocia a derecha")
        assertEquals(4.0, eval("-2 ^ 2"), 1e-12, "gramática: pow := unary (^ pow)?, o sea (-2)^2")
    }

    @Test fun `division y modulo euclidiano`() {
        assertEquals(2.5, eval("5 / 2"), 1e-12)
        assertEquals(1.0, eval("10 % 3"), 1e-12)
        assertEquals(2.0, eval("-10 % 3"), 1e-12, "módulo siempre no negativo")
        assertTrue(eval("1 % 0").isNaN())
    }

    @Test fun `comparaciones y logicos`() {
        assertEquals(1.0, eval("3 > 2"), 0.0)
        assertEquals(0.0, eval("3 <= 2"), 0.0)
        assertEquals(1.0, eval("2 == 2 && 3 != 4"), 0.0)
        assertEquals(1.0, eval("0 || 5"), 0.0)
        assertEquals(0.0, eval("!5"), 0.0)
        assertEquals(1.0, eval("!0"), 0.0)
    }

    @Test fun `condicional`() {
        assertEquals(10.0, eval("1 ? 10 : 20"), 0.0)
        assertEquals(20.0, eval("0 ? 10 : 20"), 0.0)
        assertEquals(5.0, eval("frame > 5 ? 5 : frame", ExprEnv(frame = Frame(9))), 0.0)
    }

    @Test fun `cortocircuito evita errores`() {
        assertEquals(0.0, eval("0 && desconocida"), 0.0)
        assertEquals(1.0, eval("1 || desconocida"), 0.0)
    }

    @Test fun `variables builtin`() {
        val env = ExprEnv(frame = Frame(60), fps = Fps.FPS_30, durationFrames = 90)
        assertEquals(60.0, eval("frame", env), 0.0)
        assertEquals(2.0, eval("time", env), 1e-12)
        assertEquals(30.0, eval("fps", env), 0.0)
        assertEquals(90.0, eval("duration", env), 0.0)
        assertEquals(Math.PI, eval("pi", env), 1e-15)
    }

    @Test fun `variables de contexto`() {
        val env = ExprEnv(vars = mapOf("beat" to 15.0))
        assertEquals(30.0, eval("beat * 2", env), 0.0)
        assertThrows(ExprException::class.java) { eval("otra", env) }
    }

    @Test fun `funciones builtin`() {
        assertEquals(0.0, eval("sin(0)"), 1e-12)
        assertEquals(1.0, eval("cos(0)"), 1e-12)
        assertEquals(3.0, eval("sqrt(9)"), 1e-12)
        assertEquals(2.0, eval("abs(-2)"), 0.0)
        assertEquals(2.0, eval("floor(2.7)"), 0.0)
        assertEquals(3.0, eval("ceil(2.1)"), 0.0)
        assertEquals(0.25, eval("fract(3.25)"), 1e-12)
        assertEquals(1.0, eval("clamp(5, 0, 1)"), 0.0)
        assertEquals(15.0, eval("lerp(10, 20, 0.5)"), 1e-12)
        assertEquals(0.5, eval("smoothstep(0, 10, 5)"), 1e-12)
        assertEquals(1.0, eval("step(0.5, 0.5)"), 0.0)
        assertEquals(1.0, eval("min(3, 1, 2)"), 0.0)
        assertEquals(3.0, eval("max(3, 1, 2)"), 0.0)
        assertEquals(180.0, eval("rad2deg(pi)"), 1e-9)
    }

    @Test fun `hash y ruido deterministicos`() {
        assertEquals(eval("hash1(42)"), eval("hash1(42)"), 0.0)
        assertTrue(eval("hash1(42)") in 0.0..1.0)
        assertNotEquals(eval("hash1(42)"), eval("hash1(43)"))
        // noise1 en enteros = hash1 del entero
        assertEquals(eval("hash1(3)"), eval("noise1(3)"), 1e-12)
        // continuidad aproximada
        val a = eval("noise1(3.5)")
        val b = eval("noise1(3.5001)")
        assertTrue(kotlin.math.abs(a - b) < 0.01)
    }

    @Test fun `errores de sintaxis con posicion`() {
        val e = assertThrows(ExprException::class.java) { ExprParser.parse("1 +") }
        assertTrue(e.position >= 0)
        assertThrows(ExprException::class.java) { ExprParser.parse("(1 + 2") }
        assertThrows(ExprException::class.java) { ExprParser.parse("1 2") }
        assertThrows(ExprException::class.java) { ExprParser.parse("sin()") }
        assertThrows(ExprException::class.java) { ExprParser.parse("sin(1, 2)") }
        assertThrows(ExprException::class.java) { ExprParser.parse("inventada(1)") }
        assertThrows(ExprException::class.java) { ExprParser.parse("1 $ 2") }
        assertThrows(ExprException::class.java) { ExprParser.parse("") }
    }

    @Test fun `variables libres y dependencia temporal`() {
        val e = ExprParser.parse("frame * beat + pi")
        assertEquals(setOf("frame", "beat"), e.freeVars())
        assertTrue(e.dependsOnFrameOrTime)
        assertFalse(ExprParser.parse("beat + 1").dependsOnFrameOrTime)
    }

    @Test fun `parseChecked valida variables`() {
        ExprParser.parseChecked("frame + beat", setOf("beat"))
        assertThrows(ExprException::class.java) {
            ExprParser.parseChecked("frame + otra", setOf("beat"))
        }
    }

    @Test fun `folding de constantes`() {
        assertEquals("7", ExprParser.parse("1 + 2 * 3").folded().canonical())
        assertEquals("frame", ExprParser.parse("frame + 0").folded().canonical())
        assertEquals("frame", ExprParser.parse("frame * 1").folded().canonical())
        assertEquals("5", ExprParser.parse("1 ? 5 : frame").folded().canonical())
        assertEquals("5", ExprParser.parse("sqrt(25)").folded().canonical())
        // No pliega a infinito
        assertNotEquals("Inf", ExprParser.parse("1 / 0").folded().canonical())
    }

    @Test fun `canonico ignora espacios y parentesis redundantes`() {
        assertEquals(
            ExprParser.parse("1+2*frame").canonical(),
            ExprParser.parse(" 1 + ( 2 * frame ) ").canonical(),
        )
        assertNotEquals(
            ExprParser.parse("1+2").canonical(),
            ExprParser.parse("2+1").canonical(),
        )
    }

    @Test fun `numeros con exponente y decimal`() {
        assertEquals(1500.0, eval("1.5e3"), 1e-9)
        assertEquals(0.5, eval(".5"), 1e-12)
        assertEquals(0.001, eval("1e-3"), 1e-15)
    }

    @Test fun `expresion tipica de animacion`() {
        // rebote senoidal amortiguado sobre el frame
        val src = "1 - exp(-frame / 10) * cos(frame * 0.5)"
        val e = ExprParser.parse(src)
        assertEquals(0.0, e.eval(ExprEnv(frame = Frame(0))), 1e-12)
        val late = e.eval(ExprEnv(frame = Frame(300)))
        assertTrue(kotlin.math.abs(late - 1.0) < 0.01)
    }
}
