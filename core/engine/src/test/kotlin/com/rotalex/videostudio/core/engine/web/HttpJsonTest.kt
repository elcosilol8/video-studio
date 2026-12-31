package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class HttpCoreTest {
    @Test fun headersAreCaseInsensitiveAndMultiValue() {
        val h = Headers().add("X-Test", "a").add("x-test", "b").set("Content-Type", "application/json")
        assertEquals("a", h["X-TEST"])
        assertEquals(listOf("a", "b"), h.getAll("x-test"))
        assertEquals("application/json", h["content-type"])
        h.set("x-test", "only")
        assertEquals(listOf("only"), h.getAll("X-Test"))
    }

    @Test fun headerInjectionRejected() {
        assertThrows(IllegalArgumentException::class.java) { Headers().add("X-A", "v\r\nInjected: 1") }
        assertThrows(IllegalArgumentException::class.java) { Headers().add("Bad Name", "v") }
        assertThrows(IllegalArgumentException::class.java) { Headers.parseBlock("X-A: 1\r\n folded") }
    }

    @Test fun headerBlockParsing() {
        val h = Headers.parseBlock("Host: example.com\r\nAccept: application/json\r\n")
        assertEquals("example.com", h["host"])
        assertEquals("application/json", h["accept"])
    }

    @ParameterizedTest
    @CsvSource(
        "hello world,hello%20world",
        "a/b,a%2Fb",
        "ñandú,%C3%B1and%C3%BA",
        "a+b,a%2Bb",
        "100%,100%25",
        "'~ok-._ ','~ok-._%20'",
    )
    fun percentEncoding(
        raw: String,
        encoded: String,
    ) {
        assertEquals(encoded, PercentCodec.encode(raw))
        assertEquals(raw, PercentCodec.decode(encoded))
    }

    @Test fun percentDecodeRejectsMalformed() {
        assertNull(PercentCodec.decode("%zz"))
        assertNull(PercentCodec.decode("%1"))
        assertEquals("a b", PercentCodec.decode("a+b", plusAsSpace = true))
        assertEquals("a+b", PercentCodec.decode("a+b"))
    }

    @Test fun queryParsing() {
        val q = QueryParams.parse("?a=1&a=2&b=hello+world&flag&empty=")
        assertEquals(listOf("1", "2"), q.getAll("a"))
        assertEquals("hello world", q["b"])
        assertEquals("", q["flag"])
        assertEquals(1, q.int("a"))
        assertTrue(q.bool("flag", true))
        assertEquals(listOf("x", "y"), QueryParams.parse("tags=x,y").csv("tags"))
        assertEquals("a=1&a=2&b=hello+world&flag=&empty=", q.encode())
    }

    @Test fun contentTypeParsing() {
        val ct = ContentType.parse("Application/JSON; charset=UTF-8")!!
        assertEquals("application/json", ct.mime)
        assertEquals("utf-8", ct.charset)
        assertTrue(ct.isJson)
        assertTrue(ContentType.parse("application/problem+json")!!.isJson)
        assertNull(ContentType.parse("not-a-type"))
        assertEquals("video/mp4", ContentType.forExtension("mp4").mime)
        assertEquals("image/svg+xml", ContentType.forExtension(".svg").mime)
        assertEquals(ContentType.OCTET, ContentType.forExtension("bin"))
    }

    @Test fun cookieSerializationAndPrefixes() {
        val cookie = Cookie("__Host-vs_session", "abc", maxAgeSeconds = 3600)
        val serialized = cookie.serialize()
        assertTrue(serialized.contains("Secure"))
        assertTrue(serialized.contains("HttpOnly"))
        assertTrue(serialized.contains("SameSite=Lax"))
        assertThrows(IllegalArgumentException::class.java) {
            Cookie("x", "y", secure = false, sameSite = Cookie.SameSite.NONE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Cookie("__Host-x", "y", path = "/api")
        }
        assertEquals(
            mapOf("a" to "1", "b" to "2"),
            Cookie.parseRequestHeader("a=1; b=2; a=3"),
        )
    }

    @Test fun cacheControlRoundTrip() {
        val cc =
            CacheControl(
                maxAgeSeconds = 3600,
                mustRevalidate = true,
                staleWhileRevalidateSeconds = 60,
            )
        val parsed = CacheControl.parse(cc.serialize())
        assertEquals(3600, parsed.maxAgeSeconds)
        assertTrue(parsed.mustRevalidate)
        assertEquals(60, parsed.staleWhileRevalidateSeconds)
        assertEquals("no-store", CacheControl.NO_STORE.serialize())
        assertTrue(CacheControl.immutableAsset().serialize().contains("immutable"))
    }

    @Test fun etagMatching() {
        val etag = ETags.strong("hello")
        assertTrue(ETags.matches(etag, etag))
        assertTrue(ETags.matches("W/$etag", etag))
        assertFalse(ETags.matches("W/$etag", etag, weakComparison = false))
        assertTrue(ETags.matches("*", etag))
        assertTrue(ETags.matches("\"other\", $etag", etag))
        assertFalse(ETags.matches(null, etag))
        assertEquals(etag, ETags.strong("hello"))
        assertNotEquals(etag, ETags.strong("hellp"))
    }

    @ParameterizedTest
    @CsvSource(
        "bytes=0-99,1000,0,99",
        "bytes=500-,1000,500,999",
        "bytes=-100,1000,900,999",
        "bytes=0-9999,1000,0,999",
        "bytes=999-999,1000,999,999",
    )
    fun rangeParsing(
        header: String,
        total: Long,
        start: Long,
        end: Long,
    ) {
        val result = Ranges.parse(header, total)
        assertTrue(result is RangeResult.Single)
        val range = (result as RangeResult.Single).range
        assertEquals(start, range.start)
        assertEquals(end, range.endInclusive)
        assertEquals("bytes $start-$end/$total", range.contentRange(total))
    }

    @Test fun rangeEdgeCases() {
        assertEquals(RangeResult.None, Ranges.parse(null, 100))
        assertEquals(RangeResult.None, Ranges.parse("items=0-1", 100))
        assertEquals(RangeResult.Unsatisfiable, Ranges.parse("bytes=100-", 100))
        assertEquals(RangeResult.Unsatisfiable, Ranges.parse("bytes=50-40", 100))
        assertTrue(Ranges.parse("bytes=0-9,20-29", 100) is RangeResult.Multi)
        assertArrayEquals(
            byteArrayOf(2, 3, 4),
            Ranges.slice(byteArrayOf(0, 1, 2, 3, 4, 5), ByteRange(2, 4)),
        )
    }

    @Test fun acceptNegotiation() {
        assertEquals(
            "application/json",
            AcceptNegotiation.bestMatch(
                "text/html, application/json;q=0.9",
                listOf("application/json", "text/plain"),
            ),
        )
        assertEquals(
            "text/html",
            AcceptNegotiation.bestMatch("text/*", listOf("application/json", "text/html")),
        )
        assertNull(AcceptNegotiation.bestMatch("application/json;q=0", listOf("application/json")))
        assertEquals(0.9, AcceptNegotiation.qualityFor("*/*;q=0.5, text/html;q=0.9", "text/html"), 0.001)
        assertEquals(0.5, AcceptNegotiation.qualityFor("*/*;q=0.5, text/html;q=0.9", "image/png"), 0.001)
        assertTrue(AcceptNegotiation.acceptsEncoding("gzip, deflate", "gzip"))
        assertFalse(AcceptNegotiation.acceptsEncoding("gzip;q=0", "gzip"))
        assertTrue(AcceptNegotiation.acceptsEncoding(null, "identity"))
        assertFalse(AcceptNegotiation.acceptsEncoding(null, "gzip"))
    }

    @Test fun seededRandomIsDeterministic() {
        val a = SeededRandom(7)
        val b = SeededRandom(7)
        assertEquals((1..20).map { a.nextLong() }, (1..20).map { b.nextLong() })
        val rng = SeededRandom(1)
        repeat(1000) { assertTrue(rng.nextInt(10) in 0..9) }
        assertEquals(24, rng.hex(12).length)
        assertTrue(rng.token("ses_", 12).startsWith("ses_"))
    }

    @Test fun statusClassification() {
        assertTrue(HttpStatus.OK.isSuccess)
        assertTrue(HttpStatus.NOT_FOUND.isClientError)
        assertTrue(HttpStatus.INTERNAL.isServerError)
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, HttpStatus.of(429))
        assertNull(HttpStatus.of(418))
        assertEquals(HttpMethod.GET, HttpMethod.parse("get"))
        assertTrue(HttpMethod.PUT.idempotent)
        assertFalse(HttpMethod.POST.idempotent)
    }
}

class JsonTest {
    @Test fun parsesAllValueKinds() {
        val value =
            JsonParser.parse(
                """{"s":"text","n":-12.5e2,"b":true,"z":null,"a":[1,"two",false],"o":{"x":1}}""",
            )
        val obj = value.asObject()!!
        assertEquals("text", obj.string("s"))
        assertEquals(-1250.0, obj.double("n"))
        assertEquals(true, obj.bool("b"))
        assertTrue(obj["z"]!!.isNull)
        assertEquals(3, obj.arr("a")!!.items.size)
        assertEquals(1, obj.obj("o")!!.int("x"))
    }

    @Test fun roundTripPreservesOrderAndNumbers() {
        val text = """{"big":9007199254740993,"small":1,"ratio":0.1}"""
        val parsed = JsonParser.parse(text)
        assertEquals(text, parsed.render())
        assertEquals(9007199254740993L, parsed.asObject()!!.long("big"))
    }

    @Test fun stringEscapesAndSurrogates() {
        val parsed = JsonParser.parse("""{"a":"línea\ncon \"comillas\" \uD83D\uDE00"}""")
        assertEquals("línea\ncon \"comillas\" \uD83D\uDE00", parsed.asObject()!!.string("a"))
        val rendered = JsonString("a\"b\\c\nd").render()
        assertEquals("a\"b\\c\nd", JsonParser.parse(rendered).asString())
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
        strings = [
            "{", "[1,]", "{'a':1}",
            "{\"a\":01}", "{\"a\":1}extra", "{\"a\":1,\"a\":2}", "\"unterminated",
            "tru", "01", "+1", ".5", "{\"a\":}", "[1 2]",
        ],
    )
    fun rejectsInvalidJson(text: String) {
        assertThrows(JsonParseException::class.java) { JsonParser.parse(text) }
        assertNull(JsonParser.parseOrNull(text))
    }

    @Test fun depthLimit() {
        val deep = "[".repeat(200) + "]".repeat(200)
        assertThrows(JsonParseException::class.java) { JsonParser.parse(deep) }
        val ok = "[".repeat(50) + "1" + "]".repeat(50)
        assertNotNull(JsonParser.parse(ok))
    }

    @Test fun prettyPrinting() {
        val value =
            jsonObj {
                "a" to 1
                "b" to jsonArr(listOf(JsonString("x")))
            }
        val pretty = value.render(pretty = true)
        assertTrue(pretty.contains("\n  \"a\": 1"))
        assertEquals(value, JsonParser.parse(pretty))
    }

    @Test fun builderOmitsNullsWithPutIf() {
        val obj =
            jsonObj {
                "present" to "yes"
                putIf("absent", null)
                "explicitNull" to null as String?
            }
        assertEquals(setOf("present", "explicitNull"), obj.fields.keys)
        assertTrue(obj["explicitNull"]!!.isNull)
    }

    @Test fun mergePatchSemantics() {
        val target = JsonParser.parse("""{"a":1,"b":{"c":2,"d":3},"e":4}""")
        val patch = JsonParser.parse("""{"b":{"c":null,"f":5},"e":null,"g":6}""")
        val merged = JsonPatch.mergePatch(target, patch).asObject()!!
        assertEquals(1, merged.int("a"))
        assertNull(merged.obj("b")!!.int("c"))
        assertEquals(3, merged.obj("b")!!.int("d"))
        assertEquals(5, merged.obj("b")!!.int("f"))
        assertFalse(merged.fields.containsKey("e"))
        assertEquals(6, merged.int("g"))
        assertEquals(
            JsonString("replaced"),
            JsonPatch.mergePatch(target, JsonString("replaced")),
        )
    }

    @Test fun diffAndPointer() {
        val before = JsonParser.parse("""{"a":1,"b":{"c":2},"gone":true}""")
        val after = JsonParser.parse("""{"a":1,"b":{"c":3},"new":"x"}""")
        val diff = JsonPatch.diff(before, after)!!
        assertEquals(after, JsonPatch.mergePatch(before, diff))
        assertNull(JsonPatch.diff(before, before))
        assertEquals(2, JsonPatch.pointer(before, "/b/c")!!.asLong()?.toInt())
        assertEquals(before, JsonPatch.pointer(before, ""))
        assertNull(JsonPatch.pointer(before, "/missing/deep"))
        val withSlash = jsonObj { "a/b" to 7 }
        assertEquals(7, JsonPatch.pointer(withSlash, "/a~1b")!!.asLong()?.toInt())
    }

    @Test fun canonicalFingerprintIgnoresKeyOrder() {
        val a = JsonParser.parse("""{"x":1,"y":[2,3]}""")
        val b = JsonParser.parse("""{"y":[2,3],"x":1.0}""")
        assertEquals(JsonPatch.fingerprint(a), JsonPatch.fingerprint(b))
        val c = JsonParser.parse("""{"x":2,"y":[2,3]}""")
        assertNotEquals(JsonPatch.fingerprint(a), JsonPatch.fingerprint(c))
    }

    @Test fun numberValidation() {
        assertThrows(IllegalArgumentException::class.java) { JsonNumber("01") }
        assertThrows(IllegalArgumentException::class.java) { JsonNumber.of(Double.NaN) }
        assertEquals("42", JsonNumber.of(42.0).raw)
        assertEquals("4.25", JsonNumber.of(4.25).raw)
    }
}

class ProblemsValidatorTest {
    @Test fun problemShape() {
        val response =
            Problems
                .validation("name", "required", "name is required")
                .toResponse("/api/v1/projects", "req_1")
        assertEquals(422, response.status.code)
        val body = response.json()
        assertEquals("validation-failed", body.string("code"))
        assertEquals("req_1", body.string("requestId"))
        assertEquals(
            "name",
            body
                .arr("errors")!!
                .items[0]
                .asObject()!!
                .string("field"),
        )
        assertEquals("application/problem+json", response.headers["Content-Type"])
    }

    @Test fun validatorAccumulates() {
        val v = Validator()
        v.required("name", "")
        v.email("email", "not-an-email")
        v.slug("slug", "Bad Slug!")
        v.length("bio", "x".repeat(300), 0, 100)
        v.range("fps", 999, 1, 60)
        v.oneOf("status", "nope", setOf("draft", "ready"))
        v.hexColor("color", "red")
        assertEquals(7, v.errors.size)
        val ex = assertThrows(ApiException::class.java) { v.throwIfAny() }
        assertEquals(422, ex.status.code)
        assertEquals(7, ex.fieldErrors.size)
    }

    @Test fun validatorAcceptsGoodInput() {
        val v = Validator()
        assertEquals("Jessica", v.required("name", "  Jessica  "))
        v.email("email", "jessica@example.com")
        v.slug("slug", "hazlo-ahora-2")
        v.hexColor("color", "#FFC300")
        v.id("id", "prj_abc123")
        v.throwIfAny()
    }

    @Test fun unknownFieldsRejected() {
        val v = Validator()
        v.noUnknownFields(
            jsonObj {
                "name" to "x"
                "admin" to true
            },
            setOf("name"),
        )
        assertEquals(1, v.errors.size)
        assertEquals("unknown-field", v.errors[0].code)
    }

    @Test fun cursorRoundTripAndTamper() {
        val cursor = Cursors.encode("-updatedAt", "000123", "prj_1", "secret")
        val decoded = Cursors.decode(cursor, "-updatedAt", "secret")!!
        assertEquals("prj_1", decoded.lastId)
        assertNull(Cursors.decode(cursor, "name", "secret"))
        assertNull(Cursors.decode(cursor, "-updatedAt", "other-secret"))
        assertNull(Cursors.decode("garbage!!", "-updatedAt", "secret"))
        val tampered = cursor.dropLast(2) + "AA"
        assertNull(Cursors.decode(tampered, "-updatedAt", "secret"))
    }

    @Test fun paginationLimits() {
        assertEquals(50, Pagination.limit(QueryParams()))
        assertEquals(10, Pagination.limit(QueryParams.of("limit" to "10")))
        assertThrows(ApiException::class.java) {
            Pagination.limit(QueryParams.of("limit" to "0"))
        }
        assertThrows(ApiException::class.java) {
            Pagination.limit(QueryParams.of("limit" to "9999"))
        }
        assertThrows(ApiException::class.java) {
            Pagination.limit(QueryParams.of("limit" to "abc"))
        }
    }

    @Test fun quotaProblemCarriesDetail() {
        val ex = Problems.quotaExceeded("projects", 3, 3)
        assertEquals(402, ex.status.code)
        val quota = ex.toProblem().obj("quota")!!
        assertEquals(3, quota.int("limit"))
        assertEquals("projects", quota.string("resource"))
    }
}
