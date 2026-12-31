package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsAdapterTest {
    private fun eval(
        source: String,
        bindings: JsBindingRegistry = JsStandardBindings.registry(seed = 42, timeSeconds = 1.5, frame = 45),
        budget: JsBudget = JsBudget.SETUP,
    ): JsValue {
        val engine = FakeJsEngine(bindings)
        val result = engine.evaluate(JsEvalRequest(source, budget = budget))
        assertTrue(result is LibResult.Ok, "eval failed for: $source -> ${result.errorOrNull()}")
        return (result as LibResult.Ok).value.value
    }

    private fun evalError(
        source: String,
        budget: JsBudget = JsBudget.SETUP,
    ): LibError {
        val engine = FakeJsEngine(JsStandardBindings.registry(42, 0.0, 0))
        val result = engine.evaluate(JsEvalRequest(source, budget = budget))
        assertTrue(result is LibResult.Err, "expected error for: $source, got ${result.valueOrNull()}")
        return (result as LibResult.Err).error
    }

    private fun num(source: String): Double = (eval(source) as JsValue.Num).value

    private fun str(source: String): String = (eval(source) as JsValue.Str).value

    private fun bool(source: String): Boolean = (eval(source) as JsValue.Bool).value

    @Test
    fun `arithmetic precedence and operators`() {
        assertEquals(14.0, num("2 + 3 * 4"), 1e-9)
        assertEquals(20.0, num("(2 + 3) * 4"), 1e-9)
        assertEquals(8.0, num("2 ** 3"), 1e-9)
        assertEquals(1.0, num("10 % 3"), 1e-9)
        assertEquals(2.5, num("5 / 2"), 1e-9)
        assertEquals(-5.0, num("-(3 + 2)"), 1e-9)
        assertEquals(6.0, num("1 << 1 | 4"), 1e-9)
        assertEquals(3.0, num("7 & 3"), 1e-9)
        assertTrue(bool("3 > 2 && 2 >= 2"))
        assertTrue(bool("!(1 === 2)"))
        assertEquals("yes", str("1 < 2 ? 'yes' : 'no'"))
    }

    @Test
    fun `js coercion semantics`() {
        assertEquals("12", str("1 + '2'"))
        assertEquals(12.0, num("'1' + 2 - 0"), 1e-9) // '12' coerced back to number by -
        assertEquals(3.0, num("'5' - '2'"), 1e-9)
        assertEquals(1.0, num("true + 0"), 1e-9)
        assertEquals(0.0, num("null + 0"), 1e-9)
        assertTrue(num("undefined + 1").isNaN())
    }

    @Test
    fun `equality strict and loose`() {
        assertTrue(bool("1 === 1"))
        assertFalse(bool("1 === '1'"))
        assertTrue(bool("1 == '1'"))
        assertTrue(bool("null == undefined"))
        assertFalse(bool("null === undefined"))
        assertTrue(bool("0 == false"))
        assertFalse(bool("NaN === NaN"))
        assertTrue(bool("'' == 0"))
    }

    @Test
    fun `variables assignment and compound ops`() {
        assertEquals(15.0, num("let x = 5; x += 10; x"), 1e-9)
        assertEquals(6.0, num("let x = 5; ++x"), 1e-9)
        assertEquals(5.0, num("let x = 5; x++"), 1e-9)
        assertEquals(7.0, num("let x = 5; x++; ++x; x"), 1e-9)
        assertTrue(evalError("const x = 1; x = 2;") is LibError.Trap)
        assertTrue(evalError("missing + 1") is LibError.Trap)
    }

    @Test
    fun `control flow loops and functions`() {
        assertEquals(
            55.0,
            num("function fib(n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); } fib(10)"),
            1e-9,
        )
        assertEquals(
            45.0,
            num("let sum = 0; for (let i = 0; i < 10; i++) { sum += i; } sum"),
            1e-9,
        )
        assertEquals(
            10.0,
            num("let i = 0; let sum = 0; while (i < 5) { sum += i; i++; } sum"),
            1e-9,
        )
        assertEquals(
            "big",
            str("let x = 10; if (x > 5) { 'big'; } else { 'small'; }"),
        )
        assertEquals(
            6.0,
            num("let total = 0; for (const v of [1, 2, 3]) { total += v; } total"),
            1e-9,
        )
        assertEquals(
            3.0,
            num("let count = 0; for (let i = 0; i < 10; i++) { if (i === 3) break; count++; } count"),
            1e-9,
        )
    }

    @Test
    fun `closures and arrow functions`() {
        assertEquals(
            11.0,
            num("function adder(n) { return (x) => x + n; } const add5 = adder(5); add5(6)"),
            1e-9,
        )
        assertEquals(
            30.0,
            num("const double = x => x * 2; double(15)"),
            1e-9,
        )
        assertEquals(
            6.0,
            num("[1, 2, 3].map(x => x * 2).reduce((a, b) => a + b, 0) / 2"),
            1e-9,
        )
    }

    @Test
    fun `arrays and objects`() {
        assertEquals(3.0, num("[1, 2, 3].length"), 1e-9)
        assertEquals(20.0, num("const a = [10, 20, 30]; a[1]"), 1e-9)
        assertEquals(99.0, num("const o = { x: 1, y: 2 }; o.x = 99; o.x"), 1e-9)
        assertEquals("a,b,c", str("['a', 'b', 'c'].join(',')"))
        assertEquals(2.0, num("[1, 2, 3, 4].filter(x => x % 2 === 0).length"), 1e-9)
        assertTrue(bool("[1, 2, 3].includes(2)"))
        assertEquals(1.0, num("[5, 6, 7].indexOf(6)"), 1e-9)
        assertEquals(9.0, num("const a = [1]; a[2] = 9; a[2]"), 1e-9)
        assertEquals("nested", str("const o = { a: { b: 'nested' } }; o.a.b"))
    }

    @Test
    fun `strings and template literals`() {
        assertEquals("HELLO", str("'hello'.toUpperCase()"))
        assertEquals(5.0, num("'hello'.length"), 1e-9)
        assertEquals("ell", str("'hello'.slice(1, 4)"))
        assertEquals(3.0, num("'a,b,c'.split(',').length"), 1e-9)
        assertTrue(bool("'hello world'.includes('world')"))
        assertEquals("frame 45", str("const f = 45; `frame ${'$'}{f}`"))
        assertEquals("ababab", str("'ab'.repeat(3)"))
        assertEquals("007", str("'7'.padStart(3, '0')"))
    }

    @Test
    fun `math and json builtins`() {
        assertEquals(3.0, num("Math.floor(3.7)"), 1e-9)
        assertEquals(4.0, num("Math.ceil(3.2)"), 1e-9)
        assertEquals(5.0, num("Math.max(1, 5, 3)"), 1e-9)
        assertEquals(1.0, num("Math.min(1, 5, 3)"), 1e-9)
        assertEquals(8.0, num("Math.pow(2, 3)"), 1e-9)
        assertTrue(bool("Math.abs(-2) === 2"))
        assertEquals("""{"a":1}""", str("JSON.stringify({a: 1})"))
        assertEquals(42.0, num("JSON.parse('{\"x\": 42}').x"), 1e-9)
        assertEquals("number", str("typeof 42"))
        assertEquals("string", str("typeof 'x'"))
        assertEquals("undefined", str("typeof notDefined"))
        assertEquals(12.0, num("parseInt('12px')"), 1e-9)
        assertEquals(1.5, num("parseFloat('1.5em')"), 1e-9)
    }

    @Test
    fun `host bindings are deterministic and injected`() {
        assertEquals(1.5, num("host.time()"), 1e-9)
        assertEquals(45.0, num("host.frame()"), 1e-9)
        val first = num("host.random()")
        val second = num("host.random()")
        assertEquals(first, second, 0.0)
        assertTrue(first in 0.0..1.0)
        assertEquals(0.5, num("host.lerp(0, 10, 0.05)"), 1e-9)
        assertEquals(1.0, num("host.clamp(5, 0, 1)"), 1e-9)
        assertEquals(0.5, num("host.easeInOut(0.5)"), 1e-9)
    }

    @Test
    fun `sandbox audit blocks nondeterminism and escapes`() {
        assertTrue(evalError("Date.now()") is LibError.SandboxViolation)
        assertTrue(evalError("Math.random()") is LibError.SandboxViolation)
        assertTrue(evalError("fetch('https://example.com')") is LibError.SandboxViolation)
        assertTrue(evalError("eval('1+1')") is LibError.SandboxViolation)
        assertTrue(evalError("setTimeout(() => 1, 100)") is LibError.SandboxViolation)
        // Inside a string it is data, not code.
        assertEquals("Date.now()", str("'Date.now()'"))
        assertEquals("ok", str("// Math.random()\n'ok'"))
    }

    @Test
    fun `fuel budget stops infinite loops`() {
        val error =
            evalError(
                "let i = 0; while (true) { i++; }",
                budget = JsBudget(fuel = 10_000, timeoutMs = 100),
            )
        assertTrue(error is LibError.Timeout)
    }

    @Test
    fun `call depth and unsupported syntax are declared`() {
        val error = evalError("function f() { return f(); } f()")
        assertTrue(error is LibError.Trap)
        assertTrue(evalError("class Foo {}") is LibError.Unsupported)
    }

    @Test
    fun `console log is captured`() {
        val engine = FakeJsEngine(JsBindingRegistry())
        val result =
            engine.evaluate(
                JsEvalRequest("console.log('hello', 42); 'done'"),
            ) as LibResult.Ok
        assertEquals(listOf("hello 42"), result.value.consoleLines)
        assertEquals(JsValue.Str("done"), result.value.value)
        assertTrue(result.value.fuelUsed > 0)
    }

    @Test
    fun `bytecode round trip through fake`() {
        val engine = FakeJsEngine(JsStandardBindings.registry(1, 0.0, 0))
        val module = JsModule("preset.js", "host.clamp(2, 0, 1) + 40")
        val bytecode = (engine.compile(module) as LibResult.Ok).value
        val result = engine.evaluateBytecode(bytecode) as LibResult.Ok
        assertEquals(41.0, (result.value.value as JsValue.Num).value, 1e-9)
        val corrupted = bytecode.copyOf()
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1] + 1).toByte()
        assertTrue(engine.evaluateBytecode(corrupted) is LibResult.Err)
    }

    @Test
    fun `module graph resolution order cycles and missing`() {
        val modules =
            mapOf(
                "main.js" to JsModule("main.js", "import { a } from './a.js'; import './b.js';"),
                "a.js" to JsModule("a.js", "import { c } from './c.js'; export const a = c;"),
                "b.js" to JsModule("b.js", "export const b = 2;"),
                "c.js" to JsModule("c.js", "export const c = 3;"),
            )
        val resolution = JsModuleGraph.resolve("main.js", modules)
        assertTrue(resolution.ok)
        val order = resolution.order.map { it.name }
        assertTrue(order.indexOf("c.js") < order.indexOf("a.js"))
        assertTrue(order.indexOf("a.js") < order.indexOf("main.js"))
        assertEquals("main.js", order.last())

        val cyclic =
            mapOf(
                "x.js" to JsModule("x.js", "import './y.js';"),
                "y.js" to JsModule("y.js", "import './x.js';"),
            )
        val cycleResolution = JsModuleGraph.resolve("x.js", cyclic)
        assertFalse(cycleResolution.ok)
        assertTrue(cycleResolution.cycles.isNotEmpty())

        val missing = JsModuleGraph.resolve("nope.js", modules)
        assertEquals(listOf("nope.js"), missing.missing)

        assertEquals("lib/util.js", JsModuleGraph.normalize("./lib/../lib/util", "main.js"))
        assertEquals("a/b.js", JsModuleGraph.normalize("../b.js", "a/c/main.js"))
    }

    @Test
    fun `value marshalling to and from json`() {
        val value =
            JsValue.Obj(
                mapOf(
                    "n" to JsValue.Num(1.5),
                    "s" to JsValue.Str("x"),
                    "arr" to JsValue.Arr(listOf(JsValue.Bool(true), JsValue.Null)),
                    "undef" to JsValue.Undefined,
                ),
            )
        val json = value.toJson().render()
        assertEquals("""{"n":1.5,"s":"x","arr":[true,null],"undef":null}""", json)
        val back = JsValue.fromJson(JsonParser.parseOrThrow(json))
        assertTrue(back is JsValue.Obj)
        assertEquals("1.5", JsValue.Num(1.5).toJsString())
        assertEquals("NaN", JsValue.Num(Double.NaN).toJsString())
        assertEquals("Infinity", JsValue.Num(Double.POSITIVE_INFINITY).toJsString())
        assertFalse(JsValue.Str("").truthy)
        assertTrue(JsValue.Arr(emptyList()).truthy)
    }

    @Test
    fun `source auditor blanks strings and comments`() {
        val audit =
            JsSourceAuditor.audit(
                "const s = 'eval(x)'; /* fetch(y) */ const t = 1;",
            )
        assertTrue(audit.ok, audit.violations.toString())
        val bad = JsSourceAuditor.audit("while (true) { break; }")
        assertTrue(bad.warnings.isNotEmpty())
        val oversized = JsSourceAuditor.audit("x".repeat(2000), JsSandboxPolicy(maxSourceBytes = 100))
        assertFalse(oversized.ok)
    }
}
