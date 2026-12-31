package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibsCoreTest {
    @Test
    fun `semver ordering follows spec`() {
        val ordered =
            listOf(
                "1.0.0-alpha",
                "1.0.0-alpha.1",
                "1.0.0-alpha.beta",
                "1.0.0-beta",
                "1.0.0-beta.2",
                "1.0.0-beta.11",
                "1.0.0-rc.1",
                "1.0.0",
            ).map { SemVer.parseOrThrow(it) }
        assertEquals(ordered, ordered.reversed().sorted())
        assertTrue(SemVer.parseOrThrow("2.1.1") > SemVer.parseOrThrow("2.1.0"))
        assertTrue(SemVer.parseOrThrow("0.2.0").isCompatibleWith(SemVer.parseOrThrow("0.2.9")))
        assertFalse(SemVer.parseOrThrow("0.2.0").isCompatibleWith(SemVer.parseOrThrow("0.3.0")))
        assertTrue(SemVer.parseOrThrow("1.2.3").isCompatibleWith(SemVer.parseOrThrow("1.9.0")))
    }

    @Test
    fun `semver parse rejects malformed`() {
        assertNull(SemVer.parse("1.2"))
        assertNull(SemVer.parse("01.2.3"))
        assertNull(SemVer.parse("v1.2.3"))
        assertNull(SemVer.parse("1.2.3-"))
        assertEquals("1.0.0-fixed.15.2.0", SemVer(1, 0, 0, listOf("fixed", "15", "2", "0")).toString())
        assertEquals(SemVer(1, 2, 3, build = "exp.1"), SemVer.parseOrThrow("1.2.3+exp.1"))
    }

    @Test
    fun `version constraints ranges and dynamic`() {
        val range = VersionConstraint.parse("[1.2,2.0)")!!
        assertTrue(range.accepts(SemVer(1, 2, 0)))
        assertTrue(range.accepts(SemVer(1, 99, 0)))
        assertFalse(range.accepts(SemVer(2, 0, 0)))
        assertFalse(range.accepts(SemVer(1, 1, 9)))
        val dynamic = VersionConstraint.parse("1.2.+")!!
        assertTrue(dynamic.accepts(SemVer(1, 2, 17)))
        assertFalse(dynamic.accepts(SemVer(1, 3, 0)))
        val open = VersionConstraint.parse("(,1.5]")!!
        assertTrue(open.accepts(SemVer(0, 0, 1)))
        assertTrue(open.accepts(SemVer(1, 5, 0)))
        assertFalse(open.accepts(SemVer(1, 5, 1)))
        assertNull(VersionConstraint.parse("latest.release"))
    }

    @Test
    fun `license expressions evaluate shippability`() {
        assertTrue(LicenseExpression.parse("MIT OR Apache-2.0").shippableInClosedApp())
        assertTrue(LicenseExpression.parse("MIT OR GPL-3.0-only").shippableInClosedApp())
        assertFalse(LicenseExpression.parse("MIT AND GPL-3.0-only").shippableInClosedApp())
        assertFalse(LicenseExpression.parse("AGPL-3.0-only").shippableInClosedApp())
        assertTrue(LicenseExpression.parse("(MIT OR BSD-3-Clause) AND Apache-2.0").shippableInClosedApp())
        assertEquals(
            setOf("MIT", "Apache-2.0"),
            LicenseExpression
                .parse("MIT OR Apache-2.0")
                .licenses()
                .map { it.spdxId }
                .toSet(),
        )
    }

    @Test
    fun `iso date conversion round trips`() {
        for (iso in listOf("1970-01-01", "2026-12-30", "2000-02-29", "1900-03-01", "2024-02-29")) {
            assertEquals(iso, epochDayToIso(isoToEpochDay(iso)!!), iso)
        }
        assertEquals(0L, isoToEpochDay("1970-01-01"))
        assertEquals(365L, isoToEpochDay("2027-01-01")!! - isoToEpochDay("2026-01-01")!!)
        assertNull(isoToEpochDay("2026-13-01"))
        assertNull(isoToEpochDay("not-a-date"))
    }

    @Test
    fun `sha256 matches known vectors`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Deterministic.sha256Hex(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Deterministic.sha256Hex("abc"),
        )
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Deterministic.sha256Hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
        val long = ByteArray(100_000) { (it % 251).toByte() }
        assertEquals(64, Deterministic.sha256Hex(long).length)
        assertNotEquals(Deterministic.sha256Hex(long), Deterministic.sha256Hex(long.copyOf(99_999)))
    }

    @Test
    fun `crc32 and base64 and hex round trip`() {
        assertEquals(0xCBF43926L, Deterministic.crc32("123456789".encodeToByteArray()).toLong() and 0xFFFFFFFFL)
        for (size in 0..64) {
            val bytes = ByteArray(size) { (it * 37 + 11).toByte() }
            assertTrue(bytes.contentEquals(Deterministic.base64Decode(Deterministic.base64Encode(bytes))!!))
            assertTrue(bytes.contentEquals(Deterministic.unhex(Deterministic.hex(bytes))!!))
        }
        assertEquals("TWFu", Deterministic.base64Encode("Man".encodeToByteArray()))
        assertNull(Deterministic.base64Decode("!!!="))
        assertNull(Deterministic.unhex("abc"))
    }

    @Test
    fun `seeded rng is deterministic and bounded`() {
        val a = Deterministic.Rng(42)
        val b = Deterministic.Rng(42)
        repeat(1000) { assertEquals(a.nextLong(), b.nextLong()) }
        val c = Deterministic.Rng(7)
        repeat(10_000) {
            val value = c.nextInt(6)
            assertTrue(value in 0 until 6)
            val d = c.nextDouble()
            assertTrue(d in 0.0..1.0)
        }
        assertNotEquals(Deterministic.Rng(1).nextLong(), Deterministic.Rng(2).nextLong())
    }

    @Test
    fun `selector blocks copyleft archived and missing targets`() {
        fun lib(
            id: String,
            license: License,
            maintenance: MaintenanceStatus,
            targets: Set<LibTarget>,
            lastRelease: String = "2026-12-01",
        ) = LibraryDescriptor(
            id = id,
            displayName = id,
            role = LibraryRole.JSON,
            group = "g",
            artifact = id,
            version = SemVer(1, 0, 0),
            license = LicenseExpression.Single(license),
            targets = targets,
            maintenance = maintenance,
            lastReleaseIso = lastRelease,
            investigatedOnIso = "2026-12-30",
            approxSizeKb = 100,
            nativeCode = false,
        )
        val good = lib("good", License.MIT, MaintenanceStatus.ACTIVE, VIDEO_STUDIO_TARGETS)
        val copyleft = lib("gpl", License.GPL_3, MaintenanceStatus.ACTIVE, VIDEO_STUDIO_TARGETS)
        val archived = lib("old", License.MIT, MaintenanceStatus.ARCHIVED, VIDEO_STUDIO_TARGETS)
        val partial = lib("partial", License.MIT, MaintenanceStatus.ACTIVE, setOf(LibTarget.JVM))
        val dormant = lib("dormant", License.MIT, MaintenanceStatus.DORMANT, VIDEO_STUDIO_TARGETS, "2023-08-01")

        val ranked = LibrarySelector.rank(listOf(copyleft, archived, partial, dormant, good))
        assertEquals("good", ranked.first().library.id)
        assertTrue(ranked.first().acceptable)
        assertTrue(ranked.drop(1).none { it.acceptable })
        assertEquals("good", LibrarySelector.choose(listOf(copyleft, good))?.library?.id)
        assertNull(LibrarySelector.choose(listOf(copyleft, archived)))

        val allowedPartial =
            LibrarySelector.score(
                partial,
                allowMissingTargets = VIDEO_STUDIO_TARGETS - LibTarget.JVM,
            )
        assertTrue(allowedPartial.acceptable)
        assertTrue(allowedPartial.reasons.isNotEmpty())
    }

    @Test
    fun `lib result combinators`() {
        val ok: LibResult<Int> = LibResult.Ok(2)
        assertEquals(4, ok.map { it * 2 }.valueOrNull())
        assertEquals(2, ok.recover { -1 })
        val err: LibResult<Int> = LibResult.Err(LibError.InvalidInput("nope"))
        assertNull(err.valueOrNull())
        assertEquals(-1, err.recover { -1 })
        assertTrue(LibResult.catching { throw IllegalArgumentException("bad") }.errorOrNull() is LibError.InvalidInput)
        assertTrue(LibResult.catching { error("boom") }.errorOrNull() is LibError.LibraryFailure)
    }

    @Test
    fun `byte reader writer round trip`() {
        val writer = ByteWriter()
        writer
            .u8(0xAB)
            .u16le(0x1234)
            .u16be(0x5678)
            .u32le(0xDEADBEEFL)
            .u32be(0x01020304L)
            .u64le(-42L)
            .f32le(1.5f)
            .f64le(-2.25)
            .ascii("hi")
        val reader = ByteReader(writer.toByteArray())
        assertEquals(0xAB, reader.u8())
        assertEquals(0x1234, reader.u16le())
        assertEquals(0x5678, reader.u16be())
        assertEquals(0xDEADBEEFL, reader.u32le())
        assertEquals(0x01020304L, reader.u32be())
        assertEquals(-42L, reader.u64le())
        assertEquals(1.5f, reader.f32le())
        assertEquals(-2.25, reader.f64le())
        assertEquals("hi", reader.ascii(2))
        assertTrue(reader.exhausted)
    }
}

class JsonMiniTest {
    @Test
    fun `parse and render round trip preserves numbers and order`() {
        val text = """{"b":1e2,"a":[true,null,"x\ny",-0.5],"c":{"nested":{}}}"""
        val value = JsonParser.parseOrThrow(text)
        assertEquals(text, value.render())
        val obj = value as JsonValue.Obj
        assertEquals(listOf("b", "a", "c"), obj.keys)
        assertEquals(100.0, obj.num("b"))
    }

    @Test
    fun `canonical form sorts keys recursively`() {
        val value = JsonParser.parseOrThrow("""{"b":{"d":1,"c":2},"a":3}""")
        assertEquals("""{"a":3,"b":{"c":2,"d":1}}""", JsonValue.canonicalValue(value).render())
    }

    @Test
    fun `parser rejects invalid json`() {
        for (bad in listOf(
            """{"a":1,}""",
            """[1,2,]""",
            """{"a":01}""",
            """{"a":NaN}""",
            """{'a':1}""",
            """{"a":1} extra""",
            "\"unterminated",
            """[1 2]""",
            "\"bad\\xescape\"",
            "\"lone\\ud800surrogate\"",
            """{"a":1,"a":2}""",
        )) {
            assertTrue(JsonParser.parse(bad) is LibResult.Err, "should reject: $bad")
        }
    }

    @Test
    fun `unicode escapes and surrogate pairs`() {
        val value = JsonParser.parseOrThrow("\"\\u0041\\ud83d\\ude00\\u00e9\"") as JsonValue.Str
        assertEquals("A😀é", value.value)
        assertEquals("\"A😀é\"", value.render())
    }

    @Test
    fun `pretty printing and builder`() {
        val value =
            jsonObj {
                put("name", "test")
                put("count", 3)
                put("ratio", 0.5)
                put("enabled", true)
                putStrings("tags", listOf("a", "b"))
                put("missing", null as String?)
            }
        val pretty = value.render(pretty = true)
        assertTrue(pretty.contains("\n  \"name\": \"test\""))
        assertFalse(pretty.contains("missing"))
        assertEquals(value, JsonParser.parseOrThrow(pretty))
    }

    @Test
    fun `json path queries`() {
        val root = JsonParser.parseOrThrow("""{"layers":[{"nm":"a","ks":{"o":{"k":50}}},{"nm":"b"}]}""")
        assertEquals("a", (JsonPath.query(root, "$.layers[0].nm") as JsonValue.Str).value)
        assertEquals(50.0, (JsonPath.query(root, "$.layers[0].ks.o.k") as JsonValue.Num).double)
        assertNull(JsonPath.query(root, "$.layers[9].nm"))
        assertNull(JsonPath.query(root, "layers"))
        assertEquals(2, JsonPath.findAll(root, "nm").size)
        assertTrue(JsonPath.depth(root) >= 4)
        assertTrue(JsonPath.nodeCount(root) > 5)
    }

    @Test
    fun `depth and size limits`() {
        val deep = "[".repeat(300) + "]".repeat(300)
        assertTrue(JsonParser.parse(deep) is LibResult.Err)
        val big = "\"" + "x".repeat(1000) + "\""
        assertTrue(JsonParser.parse(big, JsonParseOptions(maxBytes = 100)) is LibResult.Err)
    }

    @Test
    fun `number formatting`() {
        assertEquals("0", JsonValue.Num.of(0.0).raw)
        assertEquals("42", JsonValue.Num.of(42.0).raw)
        assertEquals("0.5", JsonValue.Num.of(0.5).raw)
        assertFalse(JsonValue.Num.isValidNumber("01"))
        assertFalse(JsonValue.Num.isValidNumber("1."))
        assertFalse(JsonValue.Num.isValidNumber(".5"))
        assertTrue(JsonValue.Num.isValidNumber("-1.5e-10"))
    }
}
