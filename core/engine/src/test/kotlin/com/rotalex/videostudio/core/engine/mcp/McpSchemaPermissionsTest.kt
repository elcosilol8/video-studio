package com.rotalex.videostudio.core.engine.mcp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class McpSchemaPermissionsTest {
    private val schema =
        McpSchema.Obj(
            description = "Demo arguments.",
            properties =
                linkedMapOf(
                    "name" to McpSchema.Str("A name.", minLength = 1, maxLength = 8),
                    "count" to McpSchema.Num("A count.", integer = true, minimum = 0.0, maximum = 10.0, default = 3.0),
                    "mode" to McpSchema.Str("Mode.", enumValues = listOf("fast", "slow"), default = "fast"),
                    "tags" to
                        McpSchema.Arr(
                            "Tags.",
                            McpSchema.Str("One tag.", maxLength = 4),
                            maxItems = 3,
                            uniqueItems = true,
                        ),
                    "nested" to
                        McpSchema.Obj(
                            "Nested.",
                            linkedMapOf("flag" to McpSchema.Bool("A flag.", default = false)),
                        ),
                ),
            required = setOf("name"),
        )
    private val validator = SchemaValidator()

    @Test
    fun `valid input gets defaults applied`() {
        val result = validator.validate(schema, parseJson("""{"name":"demo"}"""))
        val valid = result as ValidationResult.Valid
        val obj = valid.value as JsonValue.Obj
        assertEquals(3.0, (obj["count"] as JsonValue.Num).value)
        assertEquals("fast", (obj["mode"] as JsonValue.Str).value)
    }

    @Test
    fun `all violations are collected with paths`() {
        val result =
            validator.validate(
                schema,
                parseJson("""{"name":"","count":99,"mode":"wild","extra":1,"tags":["toolong","a","a","b"]}"""),
            )
        val invalid = result as ValidationResult.Invalid
        val paths = invalid.issues.map { it.path }
        assertTrue("$.name" in paths, paths.toString())
        assertTrue("$.count" in paths, paths.toString())
        assertTrue("$.mode" in paths, paths.toString())
        assertTrue("$.extra" in paths, paths.toString())
        assertTrue(paths.any { it.startsWith("$.tags") }, paths.toString())
        val rpc = invalid.toRpcError("demo")
        assertEquals(RpcErrorCodes.VALIDATION_FAILED, rpc.code)
    }

    @Test
    fun `missing required and wrong types fail`() {
        val missing = validator.validate(schema, parseJson("""{}""")) as ValidationResult.Invalid
        assertEquals(listOf("$.name"), missing.issues.map { it.path })
        val wrong = validator.validate(schema, parseJson("""{"name":7}""")) as ValidationResult.Invalid
        assertTrue(
            wrong.issues
                .single()
                .expected
                .contains("string"),
        )
        val fractional =
            validator.validate(
                schema,
                parseJson("""{"name":"x","count":1.5}"""),
            ) as ValidationResult.Invalid
        assertTrue(fractional.issues.any { it.expected == "integer" })
    }

    @Test
    fun `nested defaults and unknown nested keys`() {
        val ok =
            validator.validate(
                schema,
                parseJson("""{"name":"x","nested":{}}"""),
            ) as ValidationResult.Valid
        val nested = (ok.value as JsonValue.Obj)["nested"] as JsonValue.Obj
        assertEquals(false, (nested["flag"] as JsonValue.Bool).value)
        val bad =
            validator.validate(
                schema,
                parseJson("""{"name":"x","nested":{"nope":1}}"""),
            ) as ValidationResult.Invalid
        assertTrue(bad.issues.any { it.path == "$.nested.nope" })
    }

    @Test
    fun `schema serializes to json schema`() {
        val json = schema.toJsonSchema()
        assertEquals("object", (json["type"] as JsonValue.Str).value)
        assertEquals(false, (json["additionalProperties"] as JsonValue.Bool).value)
        val required = (json["required"] as JsonValue.Arr).items
        assertEquals(listOf("name"), required.map { (it as JsonValue.Str).value })
        val properties = json["properties"] as JsonValue.Obj
        val mode = properties["mode"] as JsonValue.Obj
        assertEquals(
            listOf("fast", "slow"),
            (mode["enum"] as JsonValue.Arr).items.map { (it as JsonValue.Str).value },
        )
    }

    @Test
    fun `policy allowlist denylist and risk ceiling`() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            McpPermissionPolicy(allowlist = setOf("a"), denylist = setOf("a"))
        }
        val allow = McpPermissionPolicy(allowlist = setOf("a"), maxRisk = ToolRisk.STATE_READ)
        assertTrue(allow.decide("a", ToolRisk.READ_ONLY) is PermissionDecision.Allowed)
        assertTrue(allow.decide("zzz", ToolRisk.READ_ONLY) is PermissionDecision.Denied)
        assertTrue(allow.decide("a", ToolRisk.JOB_START) is PermissionDecision.Denied)
        val deny = McpPermissionPolicy(denylist = setOf("a"))
        assertTrue(deny.decide("a", ToolRisk.READ_ONLY) is PermissionDecision.Denied)
        assertTrue(deny.decide("b", ToolRisk.WORKSPACE_WRITE) is PermissionDecision.Allowed)
        assertTrue(
            McpPermissionPolicy.readOnly().decide("x", ToolRisk.WORKSPACE_WRITE)
                is PermissionDecision.Denied,
        )
        assertTrue(
            McpPermissionPolicy.full().decide("x", ToolRisk.JOB_START)
                is PermissionDecision.Allowed,
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "../escape", "a/../../b", "/absolute", "a//b", "./a", "a/./b",
            ".hidden/file", "a\\b", "", "  ", "C:/windows", "a/.git/config",
        ],
    )
    fun `workspace guard rejects escapes`(path: String) {
        assertFalse(WorkspacePathGuard.isSafe(path), path)
    }

    @ParameterizedTest
    @ValueSource(strings = ["input/composition.html", "output.mp4", "a/b/c-d_e.txt"])
    fun `workspace guard accepts plain relative paths`(path: String) {
        assertTrue(WorkspacePathGuard.isSafe(path), path)
        assertEquals("/ws/$path", WorkspacePathGuard.resolve("/ws", path))
    }

    @Test
    fun `workspace guard requires a configured root`() {
        val error =
            org.junit.jupiter.api.Assertions.assertThrows(JsonRpcException::class.java) {
                WorkspacePathGuard.resolve(null, "input/a.html")
            }
        assertEquals(RpcErrorCodes.PERMISSION_DENIED, error.error.code)
    }

    @Test
    fun `rate limiter window slides with injected clock`() {
        var now = 0L
        val limiter = RateLimiter(maxCallsPerMinute = 3) { now }
        assertEquals(null, limiter.tryAcquire())
        assertEquals(null, limiter.tryAcquire())
        assertEquals(null, limiter.tryAcquire())
        val wait = limiter.tryAcquire()
        assertTrue(wait != null && wait > 0)
        now += 30_000
        assertTrue(limiter.tryAcquire() != null)
        now += 30_001
        assertEquals(null, limiter.tryAcquire())
        assertEquals(1, limiter.currentWindowCount())
        limiter.reset()
        assertEquals(0, limiter.currentWindowCount())
    }

    @Test
    fun `audit log is a bounded ring with stable sequences`() {
        var now = 100L
        val audit = AuditLog(capacity = 3) { now++ }
        repeat(5) { audit.record("tool$it", ToolRisk.READ_ONLY, AuditOutcomes.OK) }
        assertEquals(3, audit.size())
        val recent = audit.recent(10)
        assertEquals(listOf(3L, 4L, 5L), recent.map { it.sequence })
        assertEquals(3, audit.countOutcome(AuditOutcomes.OK))
        assertEquals(0, audit.countOutcome(AuditOutcomes.DENIED))
        val json = recent.last().toJson()
        assertEquals("tool4", (json["tool"] as JsonValue.Str).value)
    }

    @Test
    fun `tool arguments typed accessors`() {
        val args =
            ToolArguments(
                parseJson("""{"s":"x","i":7,"d":1.5,"b":true,"list":["a","b"],"o":{"k":1}}""")
                    as JsonValue.Obj,
            )
        assertEquals("x", args.string("s"))
        assertEquals("fallback", args.string("missing", "fallback"))
        assertEquals(7, args.int("i"))
        assertEquals(9, args.int("missing", 9))
        assertEquals(1.5, args.double("d"))
        assertTrue(args.boolean("b"))
        assertEquals(listOf("a", "b"), args.stringList("list"))
        assertEquals(1, args.obj("o").int("k"))
        assertTrue("s" in args)
        assertFalse("missing" in args)
        org.junit.jupiter.api.Assertions.assertThrows(JsonRpcException::class.java) {
            args.string("missing")
        }
    }
}
