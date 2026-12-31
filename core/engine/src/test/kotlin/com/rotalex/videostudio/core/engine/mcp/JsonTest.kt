package com.rotalex.videostudio.core.engine.mcp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JsonTest {
    @Test
    fun `parses scalars`() {
        assertEquals(JsonValue.Null, parseJson("null"))
        assertEquals(JsonValue.Bool(true), parseJson("true"))
        assertEquals(JsonValue.Bool(false), parseJson(" false "))
        assertEquals(42.0, (parseJson("42") as JsonValue.Num).value)
        assertEquals(-0.5, (parseJson("-0.5") as JsonValue.Num).value)
        assertEquals("hi", (parseJson("\"hi\"") as JsonValue.Str).value)
    }

    @Test
    fun `parses nested structures preserving order`() {
        val value = parseJson("""{"b":1,"a":[true,null,"x"],"c":{"d":2}}""") as JsonValue.Obj
        assertEquals(listOf("b", "a", "c"), value.keys.toList())
        val array = value["a"] as JsonValue.Arr
        assertEquals(3, array.size)
        assertEquals(2.0, ((value["c"] as JsonValue.Obj)["d"] as JsonValue.Num).value)
    }

    @Test
    fun `round trips compact and pretty`() {
        val source = """{"name":"reel","tags":["a","b"],"n":1.5,"ok":true,"none":null}"""
        val parsed = parseJson(source)
        assertEquals(source, parsed.toJson())
        assertEquals(parsed, parseJson(parsed.toPrettyJson()))
    }

    @Test
    fun `string escapes round trip`() {
        val original = "quote\" backslash\\ newline\n tab\t unicode é"
        val encoded = JsonWriter.quote(original)
        assertEquals(original, (parseJson(encoded) as JsonValue.Str).value)
    }

    @Test
    fun `unicode surrogate pairs decode`() {
        val parsed = parseJson("\"\\uD83D\\uDE00\"") as JsonValue.Str
        assertEquals("😀", parsed.value)
        assertEquals(parsed.value, (parseJson(parsed.toJson()) as JsonValue.Str).value)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "{",
            "[1,]",
            "{'a':1}",
            "{\"a\":1,}",
            "tru",
            "01",
            "1.",
            ".5",
            "+1",
            "\"unterminated",
            "\"bad\\xescape\"",
            "{\"a\" 1}",
            "[1 2]",
            "null null",
            "\"\\uD83D alone\"",
            "\"\\uDE00\"",
            "NaN",
            "Infinity",
        ],
    )
    fun `rejects malformed json`(source: String) {
        assertThrows(JsonParseException::class.java) { parseJson(source) }
    }

    @Test
    fun `duplicate keys are rejected by default`() {
        val error =
            assertThrows(JsonParseException::class.java) {
                parseJson("""{"id":1,"id":2}""")
            }
        assertTrue(error.message!!.contains("Duplicate"))
        val lenient = JsonParser(rejectDuplicateKeys = false).parse("""{"id":1,"id":2}""")
        assertEquals(2.0, ((lenient as JsonValue.Obj)["id"] as JsonValue.Num).value)
    }

    @Test
    fun `depth and node limits are enforced`() {
        val deep = "[".repeat(200) + "]".repeat(200)
        assertThrows(JsonParseException::class.java) { parseJson(deep) }
        val wide = "[" + (1..100).joinToString(",") { it.toString() } + "]"
        assertThrows(JsonParseException::class.java) {
            JsonParser(maxNodes = 50).parse(wide)
        }
    }

    @Test
    fun `numbers keep integral views exact`() {
        val big = parseJson("9007199254740991") as JsonValue.Num
        assertTrue(big.isIntegral)
        assertEquals(9007199254740991L, big.asLongOrNull())
        assertNull(big.asIntOrNull())
        val fraction = parseJson("1.25") as JsonValue.Num
        assertFalse(fraction.isIntegral)
        assertNull(fraction.asLongOrNull())
        assertEquals("1e3", (parseJson("1e3") as JsonValue.Num).literal)
        assertEquals("1000", JsonWriter.formatNumber(1000.0))
        assertEquals("-3", JsonWriter.formatNumber(-3.0))
    }

    @Test
    fun `canonical form sorts keys recursively`() {
        val value = parseJson("""{"b":{"d":1,"c":2},"a":[3,{"y":1,"x":2}]}""")
        assertEquals("""{"a":[3,{"x":2,"y":1}],"b":{"c":2,"d":1}}""", JsonWriter.canonical(value))
    }

    @Test
    fun `object helpers are immutable`() {
        val base = jsonObjOf("a" to JsonValue.Num.of(1))
        val extended = base.with("b", JsonValue.Num.of(2))
        assertEquals(1, base.size)
        assertEquals(listOf("a", "b"), extended.keys.toList())
        assertEquals(base, extended.without("b"))
        assertEquals(extended, base.merged(jsonObjOf("b" to JsonValue.Num.of(2))))
    }

    @Test
    fun `path lookup walks objects and arrays`() {
        val value = parseJson("""{"params":{"arguments":{"width":1080},"list":[10,20]}}""")
        assertEquals(1080.0, (value.atPath("params.arguments.width") as JsonValue.Num).value)
        assertEquals(20.0, (value.atPath("params.list.1") as JsonValue.Num).value)
        assertNull(value.atPath("params.missing"))
        assertNull(value.atPath("params.list.9"))
        assertEquals(value, value.atPath(""))
    }

    @Test
    fun `node count and depth`() {
        val value = parseJson("""{"a":[1,2,{"b":3}]}""")
        assertEquals(6, value.nodeCount())
        assertEquals(3, value.depth())
        assertEquals(0, JsonValue.Null.depth())
        assertEquals(1, JsonValue.Arr(emptyList()).depth())
    }

    @Test
    fun `sha256 matches fips vectors`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc"),
        )
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            Sha256.hex("a".repeat(1_000_000)),
        )
    }

    @Test
    fun `hex helpers and constant time equality`() {
        assertTrue(Sha256.isDigestHex("a".repeat(64)))
        assertFalse(Sha256.isDigestHex("a".repeat(63)))
        assertFalse(Sha256.isDigestHex("g".repeat(64)))
        assertEquals("00ff10", Sha256.toHex(byteArrayOf(0, -1, 16)))
        assertTrue(byteArrayOf(0, -1, 16).contentEquals(Sha256.fromHex("00ff10")))
        assertNull(Sha256.fromHex("abc"))
        assertNull(Sha256.fromHex("zz"))
        assertTrue(Sha256.constantTimeEquals("abc", "abc"))
        assertFalse(Sha256.constantTimeEquals("abc", "abd"))
        assertFalse(Sha256.constantTimeEquals("abc", "abcd"))
    }
}
