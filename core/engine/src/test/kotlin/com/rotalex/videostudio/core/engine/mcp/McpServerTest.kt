package com.rotalex.videostudio.core.engine.mcp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class McpServerTest {
    private fun server(policy: McpPermissionPolicy = McpPermissionPolicy.standard(workspaceRoot = "/ws")): McpServer =
        McpServer(McpServerConfig(policy = policy))

    private fun McpServer.call(line: String): JsonValue.Obj {
        val replies = handleLine(line)
        assertEquals(1, replies.size, "expected one reply for: $line")
        return parseJson(replies.single().toWire()) as JsonValue.Obj
    }

    private fun McpServer.initialize() {
        val reply =
            call(
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","clientInfo":{"name":"test"}}}""",
            )
        val result = reply["result"] as JsonValue.Obj
        assertEquals("2025-06-18", (result["protocolVersion"] as JsonValue.Str).value)
        assertTrue(handleLine("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").isEmpty())
        assertEquals(McpServerState.READY, state)
    }

    private fun McpServer.toolCall(
        id: Int,
        name: String,
        arguments: String,
    ): JsonValue.Obj =
        call(
            """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$arguments}}""",
        )

    private fun structured(reply: JsonValue.Obj): JsonValue.Obj {
        val result = reply["result"] as JsonValue.Obj
        assertEquals(false, (result["isError"] as JsonValue.Bool).value)
        return result["structuredContent"] as JsonValue.Obj
    }

    private fun errorCode(reply: JsonValue.Obj): Int = ((reply["error"] as JsonValue.Obj)["code"] as JsonValue.Num).asIntOrNull()!!

    @Test
    fun `initialize negotiates and gates tools`() {
        val server = server()
        val early = server.toolCall(1, "engine_info", "{}")
        assertEquals(RpcErrorCodes.NOT_INITIALIZED, errorCode(early))
        server.initialize()
        val info = structured(server.toolCall(2, "engine_info", "{}"))
        assertEquals("video-studio", (info["server"] as JsonValue.Str).value)
        val ping = server.call("""{"jsonrpc":"2.0","id":3,"method":"ping"}""")
        assertNotNull(ping["result"])
    }

    @Test
    fun `unknown protocol version falls back to latest`() {
        val server = server()
        val reply =
            server.call(
                """{"jsonrpc":"2.0","id":"abc","method":"initialize","params":{"protocolVersion":"1999-01-01"}}""",
            )
        assertEquals("abc", (reply["id"] as JsonValue.Str).value)
        val result = reply["result"] as JsonValue.Obj
        assertEquals(McpProtocol.LATEST, (result["protocolVersion"] as JsonValue.Str).value)
    }

    @Test
    fun `tools list exposes the thin set with schemas`() {
        val server = server()
        server.initialize()
        val reply = server.call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val tools = ((reply["result"] as JsonValue.Obj)["tools"] as JsonValue.Arr).items
        val names = tools.map { ((it as JsonValue.Obj)["name"] as JsonValue.Str).value }
        assertEquals(
            listOf(
                "engine_info",
                "preset_list",
                "preset_describe",
                "scene_validate",
                "render_estimate",
                "render_plan",
                "html_generate",
                "script_check",
                "script_run",
                "cache_key",
                "audit_recent",
            ),
            names,
        )
        for (tool in tools) {
            val obj = tool as JsonValue.Obj
            assertNotNull(obj["inputSchema"])
            assertTrue((obj["description"] as JsonValue.Str).value.isNotBlank())
        }
    }

    @Test
    fun `read only policy hides and denies write tools`() {
        val server = server(McpPermissionPolicy.readOnly(workspaceRoot = "/ws"))
        server.initialize()
        val reply = server.call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val names =
            ((reply["result"] as JsonValue.Obj)["tools"] as JsonValue.Arr)
                .items
                .map { ((it as JsonValue.Obj)["name"] as JsonValue.Str).value }
        assertFalse("render_plan" in names)
        assertFalse("html_generate" in names)
        assertTrue("script_run" in names)
        val denied =
            server.toolCall(
                3,
                "html_generate",
                """{"scene":{"width":100,"height":100,"durationSeconds":1,"elements":[]}}""",
            )
        assertEquals(RpcErrorCodes.PERMISSION_DENIED, errorCode(denied))
    }

    @Test
    fun `validation errors carry field issues`() {
        val server = server()
        server.initialize()
        val reply = server.toolCall(2, "preset_describe", """{"name":"nope"}""")
        assertEquals(RpcErrorCodes.VALIDATION_FAILED, errorCode(reply))
        val data = (reply["error"] as JsonValue.Obj)["data"] as JsonValue.Obj
        val issues = (data["issues"] as JsonValue.Arr).items
        assertTrue(issues.isNotEmpty())
        val unknown = server.toolCall(3, "engine_info", """{"surprise":1}""")
        assertEquals(RpcErrorCodes.VALIDATION_FAILED, errorCode(unknown))
    }

    @Test
    fun `unknown tool and method are typed errors`() {
        val server = server()
        server.initialize()
        assertEquals(
            RpcErrorCodes.TOOL_NOT_FOUND,
            errorCode(server.toolCall(2, "delete_everything", "{}")),
        )
        assertEquals(
            RpcErrorCodes.METHOD_NOT_FOUND,
            errorCode(server.call("""{"jsonrpc":"2.0","id":3,"method":"resources/list"}""")),
        )
    }

    @Test
    fun `malformed wire input never kills the server`() {
        val server = server()
        val cases =
            mapOf(
                "not json" to RpcErrorCodes.PARSE_ERROR,
                "[]" to RpcErrorCodes.INVALID_REQUEST,
                """{"jsonrpc":"1.0","id":1,"method":"ping"}""" to RpcErrorCodes.INVALID_REQUEST,
                """{"jsonrpc":"2.0","id":1.5,"method":"ping"}""" to RpcErrorCodes.INVALID_REQUEST,
                """{"jsonrpc":"2.0","id":1}""" to RpcErrorCodes.INVALID_REQUEST,
                """{"jsonrpc":"2.0","id":1,"method":"ping","extra":true}""" to
                    RpcErrorCodes.INVALID_REQUEST,
            )
        for ((line, code) in cases) {
            assertEquals(code, errorCode(server.call(line)), line)
        }
        server.initialize()
        assertNotNull(server.call("""{"jsonrpc":"2.0","id":9,"method":"ping"}""")["result"])
    }

    @Test
    fun `scene tools validate estimate plan and generate`() {
        val server = server()
        server.initialize()
        val scene =
            """{"width":1080,"height":1920,"fps":30,"durationSeconds":2,""" +
                """"background":"#0A1128","elements":[""" +
                """{"kind":"rect","id":"bg","x":0,"y":0,"width":1080,"height":1920,"fill":"#112244"},""" +
                """{"kind":"text","id":"title","text":"Hola","x":80,"y":200,"sizePx":96,"fill":"#FFFFFF"}]}"""
        val validated = structured(server.toolCall(2, "scene_validate", """{"scene":$scene}"""))
        assertEquals(true, (validated["valid"] as JsonValue.Bool).value)
        assertEquals(60L, (validated["totalFrames"] as JsonValue.Num).asLongOrNull())

        val estimate = structured(server.toolCall(3, "render_estimate", """{"scene":$scene}"""))
        assertTrue((estimate["estimatedBytes"] as JsonValue.Num).value > 0)

        val pin = "a".repeat(64)
        val planned =
            structured(
                server.toolCall(
                    4,
                    "render_plan",
                    """{"scene":$scene,"binarySha256":"$pin","outputFileName":"reel.mp4"}""",
                ),
            )
        val plan = planned["plan"] as JsonValue.Obj
        assertEquals(64, (plan["cacheKey"] as JsonValue.Str).value.length)
        assertEquals(60L, (plan["expectedFrames"] as JsonValue.Num).asLongOrNull())

        val generated = structured(server.toolCall(5, "html_generate", """{"scene":$scene}"""))
        val html = (generated["html"] as JsonValue.Str).value
        assertTrue(html.contains("window.__seek"))
        assertTrue(html.contains("Hola"))
        assertEquals("/ws/input/composition.html", (generated["outputPath"] as JsonValue.Str).value)

        val key =
            structured(
                server.toolCall(6, "cache_key", """{"scene":$scene,"binarySha256":"$pin"}"""),
            )
        assertEquals(
            (plan["cacheKey"] as JsonValue.Str).value,
            (key["cacheKey"] as JsonValue.Str).value,
        )
    }

    @Test
    fun `script tools check and run deterministically`() {
        val server = server()
        server.initialize()
        val source =
            "function draw(){ clear('#000000'); " +
                "for(let i=0;i<5;i++){ circle(100+i*50, 200, 20, '#FFC300'); } }"
        val escaped = JsonWriter.quote(source)
        val checked = structured(server.toolCall(2, "script_check", """{"source":$escaped}"""))
        assertEquals(true, (checked["valid"] as JsonValue.Bool).value)
        assertEquals(true, (checked["hasDrawFunction"] as JsonValue.Bool).value)

        val first = structured(server.toolCall(3, "script_run", """{"source":$escaped}"""))
        val second = structured(server.toolCall(4, "script_run", """{"source":$escaped}"""))
        assertEquals(true, (first["ok"] as JsonValue.Bool).value)
        assertEquals(6, (first["commandCount"] as JsonValue.Num).asIntOrNull())
        assertEquals(
            (first["fingerprintHash"] as JsonValue.Str).value,
            (second["fingerprintHash"] as JsonValue.Str).value,
        )

        val broken =
            structured(
                server.toolCall(5, "script_check", """{"source":"let x = ;"}"""),
            )
        assertEquals(false, (broken["valid"] as JsonValue.Bool).value)
    }

    @Test
    fun `audit records outcomes without arguments`() {
        val server = server()
        server.initialize()
        structured(server.toolCall(2, "engine_info", "{}"))
        server.toolCall(3, "nope_tool", "{}")
        val audit = structured(server.toolCall(4, "audit_recent", """{"limit":10}"""))
        val entries =
            (audit["entries"] as JsonValue.Arr)
                .items
                .map { it as JsonValue.Obj }
        assertTrue(
            entries.any {
                (it["tool"] as JsonValue.Str).value == "engine_info" &&
                    (it["outcome"] as JsonValue.Str).value == AuditOutcomes.OK
            },
        )
        assertTrue(
            entries.any {
                (it["outcome"] as JsonValue.Str).value == AuditOutcomes.UNKNOWN_TOOL
            },
        )
    }

    @Test
    fun `stdio loop processes a full session`() {
        val transport = QueueTransport()
        transport.enqueue(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
        )
        transport.enqueue("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        transport.enqueue(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"preset_list","arguments":{}}}""",
        )
        val server = server()
        val processed = server.serve(transport)
        assertEquals(3L, processed)
        assertEquals(McpServerState.CLOSED, server.state)
        assertEquals(2, transport.written().size)
        val presets = parseJson(transport.written()[1]) as JsonValue.Obj
        val structured = structured(presets)
        assertEquals(
            EnginePresets.ALL.size,
            (structured["presets"] as JsonValue.Arr).size,
        )
    }

    @Test
    fun `skill doc is generated from the registry`() {
        val doc = McpSkillDocGenerator.generate()
        for (name in defaultMcpTools().names()) {
            assertTrue(doc.contains("`$name`"), "doc missing $name")
        }
        assertTrue(doc.contains("render_plan"))
        assertTrue(doc.contains("-32003"))
    }

    @Test
    fun `rate limit rejects bursts`() {
        val policy =
            McpPermissionPolicy
                .standard(workspaceRoot = "/ws")
                .copy(maxCallsPerMinute = 2)
        val server = server(policy)
        server.initialize()
        structured(server.toolCall(2, "engine_info", "{}"))
        structured(server.toolCall(3, "engine_info", "{}"))
        val limited = server.toolCall(4, "engine_info", "{}")
        assertEquals(RpcErrorCodes.RATE_LIMITED, errorCode(limited))
    }
}
