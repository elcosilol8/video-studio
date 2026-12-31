package com.rotalex.videostudio.core.engine.mcp

/**
 * Thin MCP server: lifecycle, method dispatch, permission + validation
 * pipeline, and abstract stdio transport.
 *
 * The server is transport-agnostic: [McpTransport] moves one JSON-RPC
 * message per line; the host wires it to real stdin/stdout, a pipe, or an
 * in-process queue for tests. All policy decisions happen here, in one
 * place, in a fixed order: rate limit, tool lookup, permission, schema
 * validation, handler, audit. A failure at any step is a typed JSON-RPC
 * error and an audit entry; handlers never see unvalidated input.
 */

/** Line-oriented message transport (stdio in production). */
public interface McpTransport {
    /** Reads one message line; null means EOF / closed. */
    public fun readLine(): String?

    /** Writes one message line (framing newline is the transport's job). */
    public fun writeLine(line: String)

    /** Flushes buffered output when the transport buffers. */
    public fun flush() {}
}

/** In-memory transport for tests and embedded use. */
public class QueueTransport : McpTransport {
    private val inbound = ArrayDeque<String>()
    private val outbound = ArrayList<String>()

    /** Queues a client-to-server line. */
    public fun enqueue(line: String) {
        inbound.addLast(line)
    }

    /** All server-to-client lines written so far. */
    public fun written(): List<String> = outbound.toList()

    /** Clears written lines. */
    public fun clearWritten() {
        outbound.clear()
    }

    override fun readLine(): String? = if (inbound.isEmpty()) null else inbound.removeFirst()

    override fun writeLine(line: String) {
        outbound.add(line)
    }
}

/** Server lifecycle states. */
public enum class McpServerState {
    /** Waiting for `initialize`. */
    NEW,

    /** `initialize` answered; waiting for `notifications/initialized`. */
    INITIALIZING,

    /** Fully initialized; tools may be called. */
    READY,

    /** Transport closed; no further messages are processed. */
    CLOSED,
}

/** Server configuration. */
public data class McpServerConfig(
    public val serverName: String = "video-studio",
    public val serverVersion: String = "0.1.0",
    public val policy: McpPermissionPolicy = McpPermissionPolicy.standard(),
    public val instructions: String =
        "Deterministic video engine. Validate scenes before planning renders; " +
            "render_plan executes nothing, the host approves execution.",
) {
    init {
        require(serverName.isNotBlank() && serverVersion.isNotBlank()) {
            "server identity must not be blank"
        }
    }
}

/**
 * The MCP server. Single-threaded by design (stdio is sequential); all
 * mutable state is confined to the dispatch loop.
 */
public class McpServer(
    private val config: McpServerConfig = McpServerConfig(),
    private val registry: McpToolRegistry = defaultMcpTools(),
    private val codec: JsonRpcCodec = JsonRpcCodec(),
    private val validator: SchemaValidator = SchemaValidator(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    /** Current lifecycle state. */
    public var state: McpServerState = McpServerState.NEW
        private set

    /** Negotiated protocol version, set by `initialize`. */
    public var negotiatedVersion: String? = null
        private set

    /** Client identity from `initialize`, when provided. */
    public var clientName: String? = null
        private set

    /** Audit log shared with tools. */
    public val audit: AuditLog = AuditLog(clockMillis = clockMillis)

    private val rateLimiter = RateLimiter(config.policy.maxCallsPerMinute, clockMillis)
    private val context =
        McpToolContext(
            policy = config.policy,
            audit = audit,
            serverName = config.serverName,
            serverVersion = config.serverVersion,
        )

    /**
     * Serves until the transport returns EOF. Returns the number of
     * messages processed. Malformed lines get error replies; they never
     * kill the loop.
     */
    public fun serve(transport: McpTransport): Long {
        var processed = 0L
        while (true) {
            val line = transport.readLine() ?: break
            if (line.isBlank()) continue
            processed++
            val replies = handleLine(line)
            for (reply in replies) transport.writeLine(reply.toWire())
            transport.flush()
        }
        state = McpServerState.CLOSED
        return processed
    }

    /** Handles one wire line; returns zero or more replies (notifications: none). */
    public fun handleLine(line: String): List<RpcOutbound> =
        when (val decoded = codec.decode(line)) {
            is RpcDecodeResult.Rejected -> listOf(decoded.reply)
            is RpcDecodeResult.Ok -> handleMessage(decoded.message)
        }

    /** Handles one decoded message. */
    public fun handleMessage(message: RpcInbound): List<RpcOutbound> =
        when (message) {
            is RpcInbound.Notification -> {
                handleNotification(message)
                emptyList()
            }
            is RpcInbound.Request -> listOf(handleRequest(message))
        }

    private fun handleNotification(notification: RpcInbound.Notification) {
        when (notification.method) {
            McpMethods.INITIALIZED -> {
                if (state == McpServerState.INITIALIZING) state = McpServerState.READY
            }
            McpMethods.CANCELLED -> Unit // synchronous server: nothing in flight to cancel
            else -> Unit // unknown notifications are ignored per JSON-RPC
        }
    }

    private fun handleRequest(request: RpcInbound.Request): RpcOutbound =
        try {
            val result = dispatch(request)
            RpcOutbound.Result(request.id, result)
        } catch (e: JsonRpcException) {
            RpcOutbound.Failure(request.id, e.error)
        } catch (e: Exception) {
            RpcOutbound.Failure(
                request.id,
                JsonRpcError.internal(e.message?.take(256) ?: e::class.simpleName ?: "failure"),
            )
        }

    private fun dispatch(request: RpcInbound.Request): JsonValue {
        if (request.method !in McpMethods.CLIENT_METHODS) {
            throw JsonRpcException(JsonRpcError.methodNotFound(request.method))
        }
        if (request.method == McpMethods.INITIALIZE) return initialize(request.params)
        if (state == McpServerState.NEW) {
            throw JsonRpcException(
                JsonRpcError(
                    RpcErrorCodes.NOT_INITIALIZED,
                    "call initialize before ${request.method}",
                ),
            )
        }
        return when (request.method) {
            McpMethods.PING -> jsonObjOf()
            McpMethods.TOOLS_LIST -> toolsList(request.params)
            McpMethods.TOOLS_CALL -> toolsCall(request.params)
            else -> throw JsonRpcException(JsonRpcError.methodNotFound(request.method))
        }
    }

    private fun initialize(params: JsonValue): JsonValue {
        val obj =
            params as? JsonValue.Obj
                ?: throw JsonRpcException(JsonRpcError.invalidParams("initialize params must be an object"))
        val requested = obj["protocolVersion"]?.asStringOrNull()
        negotiatedVersion = McpProtocol.negotiate(requested)
        clientName = (obj["clientInfo"] as? JsonValue.Obj)?.get("name")?.asStringOrNull()
        state = McpServerState.INITIALIZING
        return jsonObjOf(
            "protocolVersion" to JsonValue.Str(negotiatedVersion ?: McpProtocol.LATEST),
            "capabilities" to
                jsonObjOf(
                    "tools" to jsonObjOf("listChanged" to JsonValue.Bool(false)),
                ),
            "serverInfo" to
                jsonObjOf(
                    "name" to JsonValue.Str(config.serverName),
                    "version" to JsonValue.Str(config.serverVersion),
                ),
            "instructions" to JsonValue.Str(config.instructions),
        )
    }

    private fun toolsList(params: JsonValue): JsonValue {
        // Pagination cursor is accepted and ignored: the list is tiny by design.
        val obj = params as? JsonValue.Obj
        val cursor = obj?.get("cursor")?.asStringOrNull()
        if (cursor != null && cursor.isNotEmpty()) {
            throw JsonRpcException(JsonRpcError.invalidParams("unknown pagination cursor"))
        }
        val visible =
            registry.all().filter { tool ->
                config.policy.decide(tool.name, tool.risk) is PermissionDecision.Allowed
            }
        return jsonObjOf(
            "tools" to JsonValue.Arr(visible.map { it.toJson() }),
        )
    }

    private fun toolsCall(params: JsonValue): JsonValue {
        val obj =
            params as? JsonValue.Obj
                ?: throw JsonRpcException(JsonRpcError.invalidParams("tools/call params must be an object"))
        val name =
            obj["name"]?.asStringOrNull()
                ?: throw JsonRpcException(JsonRpcError.invalidParams("tools/call requires a tool name"))
        val arguments = obj["arguments"] ?: jsonObjOf()
        if (arguments !is JsonValue.Obj) {
            throw JsonRpcException(JsonRpcError.invalidParams("tool arguments must be an object"))
        }

        val retryAfter = rateLimiter.tryAcquire()
        if (retryAfter != null) {
            audit.record(name, null, AuditOutcomes.RATE_LIMITED, "retry after ${retryAfter}ms")
            throw JsonRpcException(
                JsonRpcError(
                    RpcErrorCodes.RATE_LIMITED,
                    "rate limit exceeded; retry after ${retryAfter}ms",
                    jsonObjOf("retryAfterMillis" to JsonValue.Num.of(retryAfter)),
                ),
            )
        }

        val tool = registry.find(name)
        if (tool == null) {
            audit.record(name, null, AuditOutcomes.UNKNOWN_TOOL)
            throw JsonRpcException(JsonRpcError.toolNotFound(name, registry.names()))
        }

        when (val decision = config.policy.decide(tool.name, tool.risk)) {
            is PermissionDecision.Denied -> {
                audit.record(name, tool.risk, AuditOutcomes.DENIED, decision.reason)
                throw JsonRpcException(JsonRpcError.permissionDenied(name, decision.reason))
            }
            PermissionDecision.Allowed -> Unit
        }

        val validated =
            when (val result = validator.validate(tool.inputSchema, arguments)) {
                is ValidationResult.Valid -> result.value as JsonValue.Obj
                is ValidationResult.Invalid -> {
                    audit.record(name, tool.risk, AuditOutcomes.INVALID, result.issues.firstOrNull()?.path)
                    throw JsonRpcException(result.toRpcError(name))
                }
            }

        val output =
            try {
                tool.handler(ToolArguments(validated), context)
            } catch (e: JsonRpcException) {
                audit.record(name, tool.risk, AuditOutcomes.ERROR, e.error.message.take(256))
                throw e
            } catch (e: Exception) {
                audit.record(name, tool.risk, AuditOutcomes.ERROR, e.message?.take(256))
                throw JsonRpcException(
                    JsonRpcError.internal("tool '$name' failed: ${e.message?.take(256)}"),
                )
            }
        audit.record(name, tool.risk, AuditOutcomes.OK)
        return toolResult(output)
    }

    /** MCP tool result envelope: text content plus structured content. */
    private fun toolResult(output: JsonValue): JsonValue.Obj =
        jsonObjOf(
            "content" to
                JsonValue.Arr(
                    listOf(
                        jsonObjOf(
                            "type" to JsonValue.Str("text"),
                            "text" to JsonValue.Str(JsonWriter.write(output, pretty = true)),
                        ),
                    ),
                ),
            "structuredContent" to output,
            "isError" to JsonValue.Bool(false),
        )
}

/**
 * Generates the agent skill document describing this MCP server, from the
 * live registry so docs can never drift from the tools that exist.
 */
public object McpSkillDocGenerator {
    /** Renders SKILL.md-style markdown for [registry] under [config]. */
    public fun generate(
        registry: McpToolRegistry = defaultMcpTools(),
        config: McpServerConfig = McpServerConfig(),
    ): String =
        buildString {
            append("# ").append(config.serverName).append(" MCP skill\n\n")
            append("Thin, deterministic MCP server for the video-studio engine ")
            append("(version ").append(config.serverVersion).append("). ")
            append("Protocol versions: ").append(McpProtocol.SUPPORTED.joinToString(", "))
            append(". Transport: stdio, one JSON-RPC 2.0 message per line.\n\n")
            append("## Rules\n\n")
            append("- Call `initialize`, then send `notifications/initialized`, before any tool.\n")
            append("- `render_plan` executes nothing; the host verifies the binary pin and approves execution.\n")
            append("- Scenes and scripts are deterministic: same input, same output, every run.\n")
            append("- Validate with `scene_validate` / `script_check` before planning or running.\n")
            append("- Arguments are closed schemas: unknown fields are rejected.\n\n")
            append("## Tools (").append(registry.size).append(")\n\n")
            append("| Tool | Risk | Description |\n|---|---|---|\n")
            for (tool in registry.all()) {
                append("| `").append(tool.name).append("` | ").append(tool.risk.name)
                append(" | ").append(tool.description.replace("|", "\\|")).append(" |\n")
            }
            append("\n")
            for (tool in registry.all()) {
                append("### `")
                    .append(tool.name)
                    .append("` — ")
                    .append(tool.title)
                    .append("\n\n")
                append(tool.description).append("\n\n")
                append("Risk: `").append(tool.risk.name).append("`. Arguments:\n\n")
                if (tool.inputSchema.properties.isEmpty()) {
                    append("- (none)\n\n")
                } else {
                    for ((name, schema) in tool.inputSchema.properties) {
                        append("- `").append(name).append("` (").append(schema.typeName)
                        if (name in tool.inputSchema.required) append(", required")
                        append("): ").append(schema.description).append("\n")
                    }
                    append("\n")
                }
                append("Input schema:\n\n```json\n")
                append(JsonWriter.write(tool.inputSchema.toJsonSchema(), pretty = true))
                append("\n```\n\n")
            }
            append("## Errors\n\n")
            append("Failures are JSON-RPC errors with typed codes: parse -32700, ")
            append("invalid request -32600, method not found -32601, invalid params -32602, ")
            append("permission denied -32001, tool not found -32002, validation -32003 ")
            append("(with per-field issues in `data.issues`), rate limited -32004, ")
            append("not initialized -32005.\n")
        }
}
