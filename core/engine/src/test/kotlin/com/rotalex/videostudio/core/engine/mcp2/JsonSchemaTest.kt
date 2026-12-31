package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JsonSchemaTest {
    @Test
    fun `canonical form sorts keys and is stable`() {
        val value = JsonParser.parse("""{"b":1,"a":[true,null,"x"]}""")
        assertEquals("""{"a":[true,null,"x"],"b":1}""", value.canonical())
        assertEquals(value, JsonParser.parse(value.canonical()))
    }

    @Test
    fun `parser rejects duplicate keys trailing content and deep nesting`() {
        assertThrows(JsonParseException::class.java) { JsonParser.parse("""{"a":1,"a":2}""") }
        assertThrows(JsonParseException::class.java) { JsonParser.parse("{} extra") }
        assertThrows(JsonParseException::class.java) { JsonParser.parse("[".repeat(200)) }
        assertThrows(JsonParseException::class.java) { JsonParser.parse("""{"a":01}""") }
        assertThrows(JsonParseException::class.java) { JsonParser.parse("\"unterminated") }
    }

    @Test
    fun `parser handles escapes and surrogate pairs`() {
        val parsed = JsonParser.parse("\"a\\nb\\u0041\\ud83d\\ude00\"") as JsonString
        assertEquals("a\nbA\uD83D\uDE00", parsed.value)
        assertEquals(parsed, JsonParser.parse(parsed.canonical()))
    }

    @Test
    fun `numbers keep integer exactness`() {
        val big = JsonParser.parse("9007199254740991") as JsonNumber
        assertTrue(big.isIntegral())
        assertEquals(9007199254740991L, big.toLongExact())
        assertEquals("9007199254740991", big.canonical())
        val frac = JsonParser.parse("1.50") as JsonNumber
        assertFalse(frac.isIntegral())
        assertEquals("1.5", frac.canonical())
        assertThrows(IllegalArgumentException::class.java) { JsonNumber.of(Double.NaN) }
    }

    @Test
    fun `json pointer resolve set remove`() {
        val root = JsonParser.parse("""{"a":{"b":[1,2,{"c":"x"}]}}""")
        assertEquals(jStr("x"), JsonPointer.resolve(root, "/a/b/2/c"))
        assertNull(JsonPointer.resolve(root, "/a/missing"))
        val updated = JsonPointer.set(root, "/a/b/1", jNum(99))
        assertEquals(jNum(99), JsonPointer.resolve(updated, "/a/b/1"))
        val created = JsonPointer.set(JsonObject.EMPTY, "/x/y/z", jBool(true))
        assertEquals(jBool(true), JsonPointer.resolve(created, "/x/y/z"))
        val removed = JsonPointer.remove(updated, "/a/b/0")
        assertEquals(jNum(99), JsonPointer.resolve(removed, "/a/b/0"))
    }

    @Test
    fun `diff and merge patch round trip`() {
        val before = JsonParser.parse("""{"a":1,"b":{"c":2,"d":3},"e":[1]}""")
        val after = JsonParser.parse("""{"a":1,"b":{"c":20},"f":true,"e":[1,2]}""")
        val changes = JsonDiff.diff(before, after)
        assertTrue(changes.any { it.pointer == "/b/c" && it.kind == JsonChange.Kind.CHANGED })
        assertTrue(changes.any { it.pointer == "/b/d" && it.kind == JsonChange.Kind.REMOVED })
        assertTrue(changes.any { it.pointer == "/f" && it.kind == JsonChange.Kind.ADDED })
        val patch = JsonDiff.makeMergePatch(before, after)
        assertEquals(after, JsonDiff.mergePatch(before, patch))
    }

    @Test
    fun `sha256 matches known vectors`() {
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
    }

    @Test
    fun `seeded rng is deterministic`() {
        val a = SeededRng(42)
        val b = SeededRng(42)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
        val rng = SeededRng(1)
        repeat(1000) {
            val v = rng.nextInt(10)
            assertTrue(v in 0..9)
        }
    }

    @Test
    fun `schema validator reports every violation with pointers`() {
        val schema =
            S.obj(
                "title" to S.text(10),
                "count" to S.int(1, 5),
                "kind" to S.enumOf("a", "b"),
            )
        val result =
            SchemaValidator().validate(
                schema,
                jObj("title" to jStr("this is far too long"), "count" to jNum(99), "kind" to jStr("z"), "extra" to jNum(1)),
            )
        assertFalse(result.isValid)
        val pointers = result.violations.map { it.pointer }.toSet()
        assertEquals(setOf("/title", "/count", "/kind", "/extra"), pointers)
    }

    @Test
    fun `schema validator handles composition and refs`() {
        val document =
            SchemaDocument(
                root =
                    S.obj(
                        "scene" to S.ref("Scene"),
                        "mode" to AnyOfSchema(listOf(S.enumOf("auto"), S.int(0, 10))),
                    ),
                defs =
                    mapOf(
                        "Scene" to S.obj("name" to S.text(50), "startMs" to S.int(0)),
                    ),
            )
        val validator = SchemaValidator()
        assertTrue(
            validator
                .validate(
                    document,
                    jObj(
                        "scene" to jObj("name" to jStr("Hook"), "startMs" to jNum(0)),
                        "mode" to jStr("auto"),
                    ),
                ).isValid,
        )
        assertFalse(
            validator
                .validate(
                    document,
                    jObj(
                        "scene" to jObj("name" to jStr("Hook")),
                        "mode" to jStr("manual"),
                    ),
                ).isValid,
        )
    }

    @Test
    fun `formats validate factory values`() {
        assertNull(Formats.check("hex-color", "#FFC300"))
        assertNotNull(Formats.check("hex-color", "yellow"))
        assertNull(Formats.check("slug", "hazlo-ahora"))
        assertNotNull(Formats.check("slug", "Hazlo Ahora"))
        assertNull(Formats.check("language-tag", "es-AR"))
        assertNull(Formats.check("date", "2024-02-29"))
        assertNotNull(Formats.check("date", "2023-02-29"))
        assertEquals(90_000L, Formats.parseDurationMs("1m30s"))
        assertEquals(500L, Formats.parseDurationMs("500ms"))
        assertEquals("1m30s", Formats.formatDurationMs(90_000))
        assertEquals(754_000L, Formats.parseTimecodeMs("00:12:34.000"))
        assertEquals("00:12:34.000", Formats.formatTimecodeMs(754_000))
    }

    @Test
    fun `semver ordering and compatibility`() {
        assertTrue(SemVer.parse("1.0.0-alpha")!! < SemVer.parse("1.0.0")!!)
        assertTrue(SemVer.parse("1.0.0-alpha.1")!! < SemVer.parse("1.0.0-alpha.beta")!!)
        assertTrue(SemVer.parse("2.1.1")!! > SemVer.parse("2.1.0")!!)
        assertNull(SemVer.parse("1.0"))
        assertNull(SemVer.parse("v1.0.0"))
        assertTrue(SemVer(1, 2, 0).isCompatibleWith(SemVer(1, 1, 9)))
        assertFalse(SemVer(2, 0, 0).isCompatibleWith(SemVer(1, 9, 9)))
    }

    @Test
    fun `defaults materialize and examples validate for every catalog tool`() {
        for (op in OperationCatalog.operations) {
            val example = SchemaExamples.example(op.inputSchema)
            val validation = op.validateArgs(example as JsonObject)
            assertTrue(validation.isValid, "${op.name} example invalid: ${validation.summary()}")
            val effective = op.effectiveArgs(example)
            assertTrue(op.validateArgs(effective).isValid, "${op.name} effective args invalid")
        }
    }

    @Test
    fun `schema codec round trips catalog schemas`() {
        for (op in OperationCatalog.operations) {
            val decoded = SchemaCodec.decode(op.inputSchema.toJson())
            val example = op.exampleArgs ?: continue
            assertTrue(
                SchemaValidator().validate(decoded, example).isValid,
                "${op.name} decoded schema rejects its example",
            )
        }
    }

    @Test
    fun `schema compatibility detects breaking changes`() {
        val before = S.obj("title" to S.text(100), "count" to S.int(0, 10), required = setOf("title"))
        val breaking =
            S.obj(
                "title" to S.text(50),
                "count" to S.int(0, 10),
                "extra" to S.str(),
                required = setOf("title", "extra"),
            )
        val changes = SchemaCompatibility.diff(before, breaking)
        assertTrue(changes.any { it.breaking })
        assertEquals("major", SchemaCompatibility.requiredBump(changes))
        val additive =
            S.obj(
                "title" to S.text(100),
                "count" to S.int(0, 10),
                "note" to S.str(),
                required = setOf("title"),
            )
        assertFalse(SchemaCompatibility.diff(before, additive).any { it.breaking })
    }
}
