package com.rotalex.videostudio.core.engine.engine2.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonMiniTest {
    @Test
    fun renderSortedKeysCompact() {
        val value =
            JsonValue.obj(
                "zeta" to JsonValue.num(1),
                "alpha" to JsonValue.str("hola"),
                "mid" to JsonValue.bool(true),
            )
        assertEquals("""{"alpha":"hola","mid":true,"zeta":1}""", value.renderCompact())
    }

    @Test
    fun roundTripNested() {
        val original =
            JsonValue.obj(
                "name" to JsonValue.str("reel \"uno\"\n"),
                "frames" to JsonValue.num(1800),
                "ratio" to JsonValue.num(1.5),
                "tags" to JsonValue.arr(listOf(JsonValue.str("a"), JsonValue.str("b"))),
                "meta" to JsonValue.obj("ok" to JsonValue.bool(true), "missing" to JsonValue.Null),
            )
        val parsed = JsonParser.parse(original.render())
        assertEquals(original, parsed)
        val parsedCompact = JsonParser.parse(original.renderCompact())
        assertEquals(original, parsedCompact)
    }

    @Test
    fun parserStrictness() {
        assertNull(JsonParser.parse("""{"a":1,}"""))
        assertNull(JsonParser.parse("""{a:1}"""))
        assertNull(JsonParser.parse("""{"a":1,"a":2}"""))
        assertNull(JsonParser.parse("""[1,2"""))
        assertNull(JsonParser.parse("""{"a":}"""))
        assertNull(JsonParser.parse("tru"))
        assertNull(JsonParser.parse("01x"))
        assertEquals(JsonValue.Num(-12.5), JsonParser.parse("-12.5"))
        assertEquals(JsonValue.Num(1000.0), JsonParser.parse("1e3"))
    }

    @Test
    fun stringEscapes() {
        val value = JsonValue.Str("tab\tquote\"backslash\\unicodeé")
        val parsed = JsonParser.parse(value.renderCompact())
        assertEquals(value, parsed)
        assertEquals(JsonValue.Str("A"), JsonParser.parse("\"\\u0041\""))
    }

    @Test
    fun numberRenderingCanonical() {
        assertEquals("1", JsonValue.renderNumber(1.0))
        assertEquals("1.5", JsonValue.renderNumber(1.5))
        assertEquals("-0.25", JsonValue.renderNumber(-0.25))
        assertTrue(JsonValue.obj().render() == "{}")
        assertTrue(JsonValue.arr(emptyList()).render() == "[]")
    }
}
