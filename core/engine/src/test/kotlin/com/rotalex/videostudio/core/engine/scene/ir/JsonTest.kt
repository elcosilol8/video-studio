package com.rotalex.videostudio.core.engine.scene.ir

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class JsonTest {
    @Test fun `parsea valores basicos`() {
        assertEquals(JsonValue.Null, JsonParser.parse("null"))
        assertEquals(JsonValue.Bool(true), JsonParser.parse(" true "))
        assertEquals(42.0, (JsonParser.parse("42") as JsonValue.Num).value, 0.0)
        assertEquals(-0.5e2, (JsonParser.parse("-0.5e2") as JsonValue.Num).value, 0.0)
        assertEquals("hola", (JsonParser.parse("\"hola\"") as JsonValue.Str).value)
    }

    @Test fun `parsea estructuras anidadas`() {
        val v = JsonParser.parse("""{"a":[1,2,{"b":"c"}],"d":null}""") as JsonValue.Obj
        val arr = v["a"] as JsonValue.Arr
        assertEquals(3, arr.items.size)
        assertEquals("c", ((arr.items[2] as JsonValue.Obj)["b"] as JsonValue.Str).value)
        assertEquals(JsonValue.Null, v["d"])
    }

    @Test fun `escapes de string`() {
        val v = JsonParser.parse("\"a\\n\\t\\\"b\\\\ \\u00e9\"") as JsonValue.Str
        assertEquals("a\n\t\"b\\ é", v.value)
    }

    @Test fun `par sustituto unicode`() {
        val v = JsonParser.parse("\"\\ud83d\\ude00\"") as JsonValue.Str
        assertEquals("😀", v.value)
        assertThrows(JsonParseException::class.java) { JsonParser.parse("\"\\ud83d x\"") }
        assertThrows(JsonParseException::class.java) { JsonParser.parse("\"\\ude00\"") }
    }

    @Test fun `rechaza json invalido`() {
        val invalid =
            listOf(
                "",
                "{",
                "[1,]",
                "{'a':1}",
                "{\"a\":1,}",
                "01",
                "1.",
                ".5",
                "NaN",
                "Infinity",
                "+1",
                "\"sin cerrar",
                "{\"a\" 1}",
                "[1 2]",
                "tru",
                "nul",
                "{\"a\":1} extra",
                "\"\\x\"",
            )
        for (src in invalid) {
            assertThrows(JsonParseException::class.java, { JsonParser.parse(src) }, src)
        }
    }

    @Test fun `rechaza claves duplicadas`() {
        assertThrows(JsonParseException::class.java) {
            JsonParser.parse("""{"a":1,"a":2}""")
        }
    }

    @Test fun `error con linea y columna`() {
        val e =
            assertThrows(JsonParseException::class.java) {
                JsonParser.parse("{\n  \"a\": tru\n}")
            }
        assertEquals(2, e.line)
        assertTrue(e.column >= 3)
    }

    @Test fun `profundidad maxima`() {
        val deep = "[".repeat(300) + "]".repeat(300)
        assertThrows(JsonParseException::class.java) { JsonParser.parse(deep) }
        JsonParser.parse("[".repeat(50) + "1" + "]".repeat(50))
    }

    @Test fun `escritor canonico ordena claves`() {
        val v =
            JsonValue.obj(
                "b" to JsonValue.num(1),
                "a" to JsonValue.arr(listOf(JsonValue.bool(true), JsonValue.Null)),
            )
        assertEquals("""{"a":[true,null],"b":1}""", v.canonical())
        assertEquals("""{"b":1,"a":[true,null]}""", JsonWriter.write(v))
    }

    @Test fun `round trip estable`() {
        val src = """{"z":[1,2.5,-3e2],"a":{"b":"é\n"},"n":null,"t":true}"""
        val once = JsonParser.parse(src).canonical()
        val twice = JsonParser.parse(once).canonical()
        assertEquals(once, twice)
    }

    @Test fun `numeros enteros sin decimal`() {
        assertEquals("42", JsonWriter.write(JsonValue.num(42)))
        assertEquals("42", JsonWriter.write(JsonValue.num(42.0)))
        assertEquals("4.5", JsonWriter.write(JsonValue.num(4.5)))
        assertEquals("-7", JsonParser.parse("-7").canonical())
    }

    @Test fun `pretty print`() {
        val v = JsonValue.obj("a" to JsonValue.arr(listOf(JsonValue.num(1))))
        val pretty = JsonWriter.write(v, indent = "  ")
        assertTrue(pretty.contains("\n  \"a\": ["))
        assertEquals(v.canonical(), JsonParser.parse(pretty).canonical())
    }

    @Test fun `escritor escapa controles`() {
        val v = JsonValue.str("a\u0001b\"c")
        val written = JsonWriter.write(v)
        assertEquals("\"a\\u0001b\\\"c\"", written)
        assertEquals(v, JsonParser.parse(written))
    }

    @Test fun `parseOrDiagnostic no lanza`() {
        val bag = DiagnosticBag()
        assertNull(JsonParser.parseOrDiagnostic("{roto", bag))
        assertTrue(bag.has(DiagnosticCode.JSON_PARSE))
        assertNotNull(JsonParser.parseOrDiagnostic("{}", bag))
    }

    @Test fun `num integral`() {
        assertEquals(5, JsonValue.num(5.0).asInt())
        assertNull(JsonValue.num(5.5).asInt())
        assertTrue(JsonValue.num(5.0).isIntegral)
        assertFalse(JsonValue.num(5.5).isIntegral)
    }
}
