package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class ReportJsonTest {
    @Test
    public fun `human report leads with verdict and score`() {
        val text = renderHumanReport(Fixtures.check())
        assertTrue(text.startsWith("design-check hazlo-d01 (account hazlo-ahora)"))
        assertTrue(text.contains("verdict: OK"))
        assertTrue(text.contains("score: 100 (A)"))
        assertTrue(text.contains("D-01 pass"))
        assertTrue(text.contains("D-14 pass"))
    }

    @Test
    public fun `human report lists findings with evidence`() {
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(idea = null)))
        val text = renderHumanReport(Fixtures.check(design, measurements = null))
        assertTrue(text.contains("verdict: FINDINGS"))
        assertTrue(text.contains("[P0] D-01 s1:"))
        assertTrue(text.contains("measured idea missing"))
        assertTrue(text.contains("threshold one declared idea"))
    }

    @Test
    public fun `human report declares context defaults`() {
        val report =
            Fixtures.check(
                context = AccountContext.defaults("hazlo-ahora"),
                measurements = null,
            )
        val text = renderHumanReport(report)
        assertTrue(text.contains("product=defaults"))
        assertTrue(text.contains("default: PRODUCT.md missing"))
        assertTrue(text.contains("measurements=no"))
    }

    @Test
    public fun `human report shows waived and stale sections`() {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        val design =
            Fixtures.design(
                palette = palette,
                waivers =
                    listOf(
                        Waiver("D-02", WaiverScope.Video, "data series color"),
                        Waiver("D-05", WaiverScope.Video, "old kicker waiver"),
                    ),
            )
        val text = renderHumanReport(Fixtures.check(design, measurements = null))
        assertTrue(text.contains("waived:"))
        assertTrue(text.contains("waived: data series color"))
        assertTrue(text.contains("stale waivers:"))
        assertTrue(text.contains("D-05"))
    }

    @Test
    public fun `json report has editorial qa rule shape`() {
        val json = parseJson(renderJsonReport(Fixtures.check())) as JsonValue.Obj
        assertEquals("hazlo-d01", (json["video"] as JsonValue.Str).value)
        assertEquals(0.0, (json["exitCode"] as JsonValue.Num).value)
        val rules = (json["rules"] as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals(14, rules.size)
        assertEquals("D-01", (rules[0]["id"] as JsonValue.Str).value)
        assertEquals("pass", (rules[0]["status"] as JsonValue.Str).value)
        assertTrue(rules.all { it["detail"] != null })
        val score = json["score"] as JsonValue.Obj
        assertEquals(100.0, (score["score"] as JsonValue.Num).value)
        assertEquals("A", (score["grade"] as JsonValue.Str).value)
    }

    @Test
    public fun `json report carries findings and waivers`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(idea = null)),
                waivers = listOf(Waiver("D-09", WaiverScope.Video, "unused")),
            )
        val json =
            parseJson(
                renderJsonReport(Fixtures.check(design, measurements = null)),
            ) as JsonValue.Obj
        val findings = (json["findings"] as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertTrue(findings.any { (it["rule"] as JsonValue.Str).value == "D-01" })
        val waivers = json["waivers"] as JsonValue.Obj
        val stale = (waivers["stale"] as JsonValue.Arr).items
        assertEquals(1, stale.size)
    }

    @Test
    public fun `json writer escapes strings`() {
        val value =
            jsonObject(
                "quote" to "say \"hi\"".json(),
                "newline" to "a\nb".json(),
                "backslash" to "a\\b".json(),
                "accent" to "Hacé".json(),
                "control" to "".json(),
            )
        val text = writeJson(value, pretty = false)
        assertTrue(text.contains("\\\"hi\\\""))
        assertTrue(text.contains("a\\nb"))
        assertTrue(text.contains("a\\\\b"))
        assertTrue(text.contains("Hacé"))
        val parsed = parseJson(text) as JsonValue.Obj
        assertEquals("say \"hi\"", (parsed["quote"] as JsonValue.Str).value)
        assertEquals("a\nb", (parsed["newline"] as JsonValue.Str).value)
    }

    @Test
    public fun `json writer formats numbers without noise`() {
        assertEquals("42", writeJson(42.json(), pretty = false))
        assertEquals("4.5", writeJson(4.5.json(), pretty = false))
        assertEquals("0.25", writeJson(0.25.json(), pretty = false))
        assertEquals("-3", writeJson((-3).json(), pretty = false))
        assertThrows(IllegalArgumentException::class.java) {
            writeJson(Double.NaN.json(), pretty = false)
        }
    }

    @Test
    public fun `json pretty printing indents and compact does not`() {
        val value = jsonObject("a" to jsonArray(listOf(1.json(), 2.json())))
        val pretty = writeJson(value)
        assertTrue(pretty.contains("\n  \"a\""))
        assertEquals("{\"a\":[1,2]}", writeJson(value, pretty = false))
        assertEquals("[]", writeJson(jsonArray(emptyList())))
        assertEquals("{}", writeJson(jsonObject()))
    }

    @Test
    public fun `json parser reads full grammar`() {
        val parsed =
            parseJson(
                """{"a":[1,-2.5e2,true,false,null,"xA"],"b":{"c":"d"}}""",
            ) as JsonValue.Obj
        val array = (parsed["a"] as JsonValue.Arr).items
        assertEquals(1.0, (array[0] as JsonValue.Num).value)
        assertEquals(-250.0, (array[1] as JsonValue.Num).value)
        assertEquals(true, (array[2] as JsonValue.Bool).value)
        assertEquals(JsonValue.Null, array[4])
        assertEquals("xA", (array[5] as JsonValue.Str).value)
        val nested = parsed["b"] as JsonValue.Obj
        assertEquals("d", (nested["c"] as JsonValue.Str).value)
    }

    @Test
    public fun `json parser rejects malformed input with offset`() {
        assertThrows(JsonParseException::class.java) { parseJson("{") }
        assertThrows(JsonParseException::class.java) { parseJson("[1,]") }
        assertThrows(JsonParseException::class.java) { parseJson("{\"a\":}") }
        assertThrows(JsonParseException::class.java) { parseJson("tru") }
        assertThrows(JsonParseException::class.java) { parseJson("{} extra") }
        assertThrows(JsonParseException::class.java) { parseJson("\"unterminated") }
    }

    @Test
    public fun `json round trip preserves report`() {
        val report =
            Fixtures.check(
                Fixtures.design(scenes = listOf(Fixtures.scene(idea = null))),
                measurements = null,
            )
        val once = renderJsonReport(report)
        val twice = writeJson(parseJson(once))
        assertEquals(once, twice)
    }

    @Test
    public fun `gate json and line render`() {
        val gate =
            evaluateGate(
                Fixtures.check(Fixtures.design(scenes = listOf(Fixtures.scene(idea = null))), measurements = null),
            )
        val json = gateToJson(gate, GatePolicy.STANDARD)
        assertEquals("fail", (json["decision"] as JsonValue.Str).value)
        assertEquals(false, (json["mayShip"] as JsonValue.Bool).value)
        val line = renderGateLine(gate)
        assertTrue(line.startsWith("gate: fail"))
        assertTrue(line.contains("D-01"))
    }
}
