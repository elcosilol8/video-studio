package com.rotalex.videostudio.core.engine.script

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScriptEvaluatorTest {
    private val interpreter = ScriptInterpreter()

    private fun context(
        frame: Long = 0,
        seed: Long = 42,
        params: Map<String, ScriptValue> = emptyMap(),
    ): ScriptFrameContext =
        ScriptFrameContext(
            width = 1080,
            height = 1920,
            frameIndex = frame,
            fps = 30.0,
            durationSeconds = 5.0,
            seed = seed,
            params = params,
        )

    private fun run(
        source: String,
        frame: Long = 0,
        seed: Long = 42,
        limits: ScriptLimits = ScriptLimits(),
    ): ScriptRunResult = interpreter.evaluate(source, context(frame, seed), limits)

    private fun returned(source: String): ScriptValue = run(source).returnValue

    @Test
    fun `arithmetic precedence and strict equality`() {
        assertEquals(ScriptValue.Num(7.0), returned("return 1 + 2 * 3;"))
        assertEquals(ScriptValue.Num(9.0), returned("return (1 + 2) * 3;"))
        assertEquals(ScriptValue.Num(1.0), returned("return 10 % 3;"))
        assertEquals(ScriptValue.Bool(false), returned("return '1' == 1;"))
        assertEquals(ScriptValue.Bool(true), returned("return 'a' < 'b';"))
        assertEquals(ScriptValue.Str("n=42"), returned("return 'n=' + 42;"))
        assertEquals(ScriptValue.Bool(true), returned("return !false && 1 < 2 || false;"))
        assertEquals(ScriptValue.Num(5.0), returned("return true ? 5 : 6;"))
    }

    @Test
    fun `variables const and scoping`() {
        assertEquals(
            ScriptValue.Num(3.0),
            returned("let x = 1; { let x = 2; } x += 2; return x;"),
        )
        assertThrows(ScriptException::class.java) { run("const x = 1; x = 2;") }
        assertThrows(ScriptException::class.java) { run("return missing;") }
        assertThrows(ScriptException::class.java) { run("missing = 1;") }
        assertThrows(ScriptException::class.java) { run("let width = 1;") }
    }

    @Test
    fun `loops break continue and compound assignment`() {
        val source =
            """
            let total = 0;
            for (let i = 0; i < 10; i++) {
              if (i == 3) continue;
              if (i == 7) break;
              total += i;
            }
            let j = 0;
            while (j < 3) { j++; }
            return total + j;
            """.trimIndent()
        assertEquals(ScriptValue.Num(21.0), returned(source))
    }

    @Test
    fun `functions closures recursion and arrows`() {
        val source =
            """
            function fib(n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); }
            let counter = 0;
            let inc = () => { counter += 1; return counter; };
            inc(); inc();
            return fib(10) + inc();
            """.trimIndent()
        assertEquals(ScriptValue.Num(58.0), returned(source))
        assertThrows(ScriptException::class.java) { run("let f = (a) => a; return f();") }
        assertThrows(ScriptException::class.java) { run("let x = 1; return x();") }
    }

    @Test
    fun `arrays and objects`() {
        val source =
            """
            let values = [3, 1, 2];
            push(values, 4);
            values[0] = 9;
            let config = {width: 1080};
            config.height = 1920;
            return values[0] + len(values) + config.width + config.height + len(keys(config));
            """.trimIndent()
        assertEquals(ScriptValue.Num(3015.0), returned(source))
        assertThrows(ScriptException::class.java) { run("let a = [1]; return a[5];") }
        assertThrows(ScriptException::class.java) { run("let a = [1]; a[3] = 2;") }
        assertEquals(ScriptValue.Null, returned("let o = {}; return o.missing;"))
    }

    @Test
    fun `draw emits typed commands in order`() {
        val result =
            run(
                """
                function draw() {
                  clear('#0A1128');
                  rect(80, 400, 920, 600, '#16213E', 32);
                  circle(width / 2, 1200, 40, rgb(255, 195, 0));
                  text('Hola', 80, 200, 96, '#FFFFFF', 'center', true);
                  save(); translate(10, 20); rotate(0.5);
                  line(0, 0, 100, 100, '#4CC9F0', 4);
                  restore();
                }
                """.trimIndent(),
            )
        assertEquals(9, result.commands.size)
        assertTrue(result.commands[0] is DrawCommand.Clear)
        val rect = result.commands[1] as DrawCommand.Rect
        assertEquals(32.0, rect.cornerRadius)
        val circle = result.commands[2] as DrawCommand.Circle
        assertEquals(540.0, circle.cx)
        assertEquals(0xFFFFC300, circle.fill)
        val text = result.commands[3] as DrawCommand.Text
        assertEquals(ScriptTextAlign.CENTER, text.align)
        assertTrue(text.bold)
        assertTrue(DrawCommandAnalysis.isBalanced(result.commands))
        assertEquals(1, DrawCommandAnalysis.maxSaveDepth(result.commands))
        val bounds = DrawCommandAnalysis.bounds(result.commands)!!
        assertTrue(bounds.intersectsFrame(1080.0, 1920.0))
    }

    @Test
    fun `frame context globals are exact`() {
        val result =
            run(
                "return frame * 1000 + time * 30 + progress * 10 + width + height;",
                frame = 30,
            )
        // frame 30 at 30fps: time 1s, progress 0.2
        assertEquals(ScriptValue.Num(30000.0 + 30.0 + 2.0 + 1080.0 + 1920.0), result.returnValue)
    }

    @Test
    fun `seeded randomness is deterministic per frame`() {
        val source =
            """
            function draw() {
              for (let i = 0; i < 20; i++) {
                circle(randRange(0, width), randRange(0, height), randInt(4, 24), '#FFFFFF');
              }
            }
            """.trimIndent()
        val a = run(source, frame = 7)
        val b = run(source, frame = 7)
        val c = run(source, frame = 8)
        val d = run(source, frame = 7, seed = 43)
        assertEquals(
            DrawCommandAnalysis.fingerprint(a.commands),
            DrawCommandAnalysis.fingerprint(b.commands),
        )
        assertFalse(
            DrawCommandAnalysis.fingerprint(a.commands) ==
                DrawCommandAnalysis.fingerprint(c.commands),
        )
        assertFalse(
            DrawCommandAnalysis.fingerprint(a.commands) ==
                DrawCommandAnalysis.fingerprint(d.commands),
        )
    }

    @Test
    fun `noise and easing helpers behave`() {
        val value = returned("return noise2(1.5, 2.5);") as ScriptValue.Num
        assertTrue(value.value in 0.0..1.0)
        assertEquals(value, returned("return noise2(1.5, 2.5);"))
        assertEquals(ScriptValue.Num(0.0), returned("return easeIn(0);"))
        assertEquals(ScriptValue.Num(1.0), returned("return easeOut(1);"))
        assertEquals(ScriptValue.Num(5.0), returned("return clamp(9, 0, 5);"))
        assertEquals(ScriptValue.Num(15.0), returned("return lerp(10, 20, 0.5);"))
        assertEquals(ScriptValue.Num(50.0), returned("return mapRange(0.5, 0, 1, 0, 100);"))
    }

    @Test
    fun `limits stop runaway scripts`() {
        val stepError =
            assertThrows(ScriptException::class.java) {
                run("while (true) { }", limits = ScriptLimits(maxSteps = 10_000))
            }
        assertEquals("limit", stepError.phase)
        val depthError =
            assertThrows(ScriptException::class.java) {
                run(
                    "function f(n) { return f(n + 1); } return f(0);",
                    limits = ScriptLimits(maxCallDepth = 32),
                )
            }
        assertEquals("limit", depthError.phase)
        assertThrows(ScriptException::class.java) {
            run(
                "for (let i = 0; i < 100; i++) { circle(0, 0, 1, '#FFF'); }",
                limits = ScriptLimits(maxDrawCommands = 10),
            )
        }
        assertThrows(ScriptException::class.java) {
            run(
                "let a = []; for (let i = 0; i < 100; i++) { push(a, i); }",
                limits = ScriptLimits(maxArraySize = 10),
            )
        }
    }

    @Test
    fun `non finite draw coordinates are rejected`() {
        assertThrows(ScriptException::class.java) { run("circle(1 / 0, 0, 10, '#FFF');") }
        assertThrows(ScriptException::class.java) { run("rect(0, 0, 0 / 0, 10, '#FFF');") }
        assertThrows(ScriptException::class.java) { run("circle(0, 0, 10, 'not-a-color');") }
    }

    @Test
    fun `params reach the script`() {
        val result =
            interpreter.evaluate(
                "return params.title;",
                context(params = mapOf("title" to ScriptValue.Str("Hola"))),
            )
        assertEquals(ScriptValue.Str("Hola"), result.returnValue)
    }

    @Test
    fun `compile caches identity and rejects forbidden globals`() {
        val compiled = interpreter.compile("function draw() { clear('#000'); }")
        assertTrue(compiled.hasDrawFunction)
        assertEquals(64, compiled.sourceHash.length)
        val result = interpreter.run(compiled, context(), ScriptLimits())
        assertEquals(1, result.commands.size)
        assertThrows(ScriptException::class.java) {
            interpreter.compile("let x = eval;")
        }
    }

    @Test
    fun `quickjs contract verification`() {
        val good =
            QuickJsCapabilities(
                providedGlobals = ScriptGlobals.NAMES.toSet(),
                deterministic = true,
                enforcesStepLimit = true,
                enforcesMemoryLimit = true,
                typedDrawCommands = true,
                isolatedPerJob = true,
            )
        assertTrue(QuickJsContract.verify(good).isEmpty())
        val bad =
            good.copy(
                providedGlobals = ScriptGlobals.NAMES.toSet() - "rand" + "fetch",
                deterministic = false,
            )
        val problems = QuickJsContract.verify(bad)
        assertTrue(problems.any { it.contains("missing host globals") })
        assertTrue(problems.any { it.contains("forbidden globals") })
        assertTrue(problems.any { it.contains("determinism") })
    }

    @Test
    fun `color helpers`() {
        assertEquals(0xFFFFC300, ScriptColor.parseHex("#FFC300"))
        // #FC3 expands each nibble: FF CC 33.
        assertEquals(0xFFFFCC33, ScriptColor.parseHex("#FC3"))
        assertEquals("#FFFFC300", ScriptColor.toHex(0xFFFFC300))
        assertEquals("rgba(255,195,0,1)", ScriptColor.toCssRgba(0xFFFFC300))
        assertEquals(null, ScriptColor.parseHex("red"))
        assertEquals(0xFF808080, ScriptColor.lerp(0xFF000000, 0xFFFFFFFF, 0.5))
    }
}
