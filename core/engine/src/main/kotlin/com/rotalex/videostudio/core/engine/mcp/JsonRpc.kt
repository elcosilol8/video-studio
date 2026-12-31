package com.rotalex.videostudio.core.engine.mcp

/**
 * JSON-RPC 2.0 message model for the MCP transport.
 *
 * Only the subset MCP needs is implemented, but it is implemented strictly:
 * `jsonrpc` must be exactly `"2.0"`, ids are string/number/null (never
 * fractional, never boolean, never a container), notifications carry no id,
 * batch payloads are rejected because MCP forbids them, and every failure
 * maps to a typed [JsonRpcError] with the standard code table.
 */

/** A JSON-RPC request id: string, integral number, or explicit null. */
public sealed interface RpcId {
    /** String id. */
    public data class Str(
        public val value: String,
    ) : RpcId

    /** Integral numeric id. */
    public data class Num(
        public val value: Long,
    ) : RpcId

    /** Explicit `null` id (allowed by the spec, discouraged; kept for error replies). */
    public data object Null : RpcId

    /** JSON representation of this id. */
    public fun toJson(): JsonValue =
        when (this) {
            is Str -> JsonValue.Str(value)
            is Num -> JsonValue.Num.of(value)
            Null -> JsonValue.Null
        }

    public companion object {
        /**
         * Parses an id from JSON. Returns null when the shape is invalid
         * (fractional number, boolean, array, object, over-long string).
         */
        public fun fromJson(value: JsonValue): RpcId? =
            when (value) {
                JsonValue.Null -> Null
                is JsonValue.Str -> if (value.value.length <= 128) Str(value.value) else null
                is JsonValue.Num -> value.asLongOrNull()?.let { Num(it) }
                else -> null
            }
    }
}

/** Standard JSON-RPC 2.0 error codes plus the MCP/engine extension range. */
public object RpcErrorCodes {
    public const val PARSE_ERROR: Int = -32700
    public const val INVALID_REQUEST: Int = -32600
    public const val METHOD_NOT_FOUND: Int = -32601
    public const val INVALID_PARAMS: Int = -32602
    public const val INTERNAL_ERROR: Int = -32603

    /** Server-defined range starts here (-32000..-32099). */
    public const val PERMISSION_DENIED: Int = -32001
    public const val TOOL_NOT_FOUND: Int = -32002
    public const val VALIDATION_FAILED: Int = -32003
    public const val RATE_LIMITED: Int = -32004
    public const val NOT_INITIALIZED: Int = -32005
    public const val PAYLOAD_TOO_LARGE: Int = -32006
    public const val CONFLICT: Int = -32007
    public const val UNSUPPORTED_VERSION: Int = -32008

    /** Human-readable default message for a code, used when none is supplied. */
    public fun defaultMessage(code: Int): String =
        when (code) {
            PARSE_ERROR -> "Parse error"
            INVALID_REQUEST -> "Invalid Request"
            METHOD_NOT_FOUND -> "Method not found"
            INVALID_PARAMS -> "Invalid params"
            INTERNAL_ERROR -> "Internal error"
            PERMISSION_DENIED -> "Permission denied"
            TOOL_NOT_FOUND -> "Tool not found"
            VALIDATION_FAILED -> "Validation failed"
            RATE_LIMITED -> "Rate limited"
            NOT_INITIALIZED -> "Server not initialized"
            PAYLOAD_TOO_LARGE -> "Payload too large"
            CONFLICT -> "Conflict"
            UNSUPPORTED_VERSION -> "Unsupported protocol version"
            else -> "Server error"
        }
}

/** Typed JSON-RPC error; [data] carries structured detail (validation paths, tool names). */
public data class JsonRpcError(
    public val code: Int,
    public val message: String = RpcErrorCodes.defaultMessage(code),
    public val data: JsonValue? = null,
) {
    /** JSON representation: `{code, message, data?}`. */
    public fun toJson(): JsonValue.Obj {
        val base =
            jsonObjOf(
                "code" to JsonValue.Num.of(code),
                "message" to JsonValue.Str(message),
            )
        return if (data == null) base else base.with("data", data)
    }

    public companion object {
        public fun parseError(detail: String): JsonRpcError = JsonRpcError(RpcErrorCodes.PARSE_ERROR, "Parse error: $detail")

        public fun invalidRequest(detail: String): JsonRpcError = JsonRpcError(RpcErrorCodes.INVALID_REQUEST, "Invalid Request: $detail")

        public fun methodNotFound(method: String): JsonRpcError =
            JsonRpcError(
                RpcErrorCodes.METHOD_NOT_FOUND,
                "Method not found: $method",
                jsonObjOf("method" to JsonValue.Str(method)),
            )

        public fun invalidParams(
            detail: String,
            data: JsonValue? = null,
        ): JsonRpcError = JsonRpcError(RpcErrorCodes.INVALID_PARAMS, "Invalid params: $detail", data)

        public fun internal(detail: String = "unexpected failure"): JsonRpcError =
            JsonRpcError(RpcErrorCodes.INTERNAL_ERROR, "Internal error: $detail")

        public fun permissionDenied(
            tool: String,
            reason: String,
        ): JsonRpcError =
            JsonRpcError(
                RpcErrorCodes.PERMISSION_DENIED,
                "Permission denied for tool '$tool': $reason",
                jsonObjOf("tool" to JsonValue.Str(tool), "reason" to JsonValue.Str(reason)),
            )

        public fun toolNotFound(
            tool: String,
            known: List<String>,
        ): JsonRpcError =
            JsonRpcError(
                RpcErrorCodes.TOOL_NOT_FOUND,
                "Tool not found: $tool",
                jsonObjOf(
                    "tool" to JsonValue.Str(tool),
                    "knownTools" to JsonValue.Arr(known.map { JsonValue.Str(it) }),
                ),
            )
    }
}

/** Exception form of [JsonRpcError] so handlers can throw instead of returning. */
public class JsonRpcException(
    public val error: JsonRpcError,
) : RuntimeException("JSON-RPC ${error.code}: ${error.message}")

/** Inbound JSON-RPC message after structural validation. */
public sealed interface RpcInbound {
    /** A request expecting a response; [params] defaults to an empty object. */
    public data class Request(
        public val id: RpcId,
        public val method: String,
        public val params: JsonValue,
    ) : RpcInbound

    /** A notification: no id, no response is ever sent. */
    public data class Notification(
        public val method: String,
        public val params: JsonValue,
    ) : RpcInbound
}

/** Outbound JSON-RPC message. */
public sealed interface RpcOutbound {
    /** Successful response. */
    public data class Result(
        public val id: RpcId,
        public val result: JsonValue,
    ) : RpcOutbound

    /** Error response; id is [RpcId.Null] when the request id could not be determined. */
    public data class Failure(
        public val id: RpcId,
        public val error: JsonRpcError,
    ) : RpcOutbound

    /** Server-initiated notification (progress, logging). */
    public data class Notification(
        public val method: String,
        public val params: JsonValue,
    ) : RpcOutbound

    /** Serializes to the wire object. */
    public fun toJson(): JsonValue.Obj =
        when (this) {
            is Result ->
                jsonObjOf(
                    "jsonrpc" to JsonValue.Str("2.0"),
                    "id" to id.toJson(),
                    "result" to result,
                )
            is Failure ->
                jsonObjOf(
                    "jsonrpc" to JsonValue.Str("2.0"),
                    "id" to id.toJson(),
                    "error" to error.toJson(),
                )
            is Notification ->
                jsonObjOf(
                    "jsonrpc" to JsonValue.Str("2.0"),
                    "method" to JsonValue.Str(method),
                    "params" to params,
                )
        }

    /** Compact wire text (one line; stdio framing adds the newline). */
    public fun toWire(): String = toJson().toJson()
}

/** Outcome of decoding one wire line: a message, or an error reply to send back. */
public sealed interface RpcDecodeResult {
    /** Structurally valid inbound message. */
    public data class Ok(
        public val message: RpcInbound,
    ) : RpcDecodeResult

    /** Invalid input; [reply] is the error response to write (never null for requests). */
    public data class Rejected(
        public val reply: RpcOutbound.Failure,
    ) : RpcDecodeResult
}

/**
 * Decoder/encoder for single JSON-RPC messages. Stateless and thread-safe;
 * size limits are enforced before parsing so a hostile peer cannot force a
 * multi-megabyte allocation through the stdio transport.
 */
public class JsonRpcCodec(
    private val maxMessageChars: Int = 1_048_576,
    private val parser: JsonParser = JsonParser(),
) {
    init {
        require(maxMessageChars >= 1024) { "maxMessageChars too small: $maxMessageChars" }
    }

    /** Decodes one wire line. Never throws: every failure becomes [RpcDecodeResult.Rejected]. */
    public fun decode(line: String): RpcDecodeResult {
        if (line.length > maxMessageChars) {
            return rejected(
                RpcId.Null,
                JsonRpcError(
                    RpcErrorCodes.PAYLOAD_TOO_LARGE,
                    "Message of ${line.length} chars exceeds limit $maxMessageChars",
                ),
            )
        }
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            return rejected(RpcId.Null, JsonRpcError.invalidRequest("empty message"))
        }
        val parsed =
            try {
                parser.parse(trimmed)
            } catch (e: JsonParseException) {
                return rejected(RpcId.Null, JsonRpcError.parseError(e.message ?: "malformed JSON"))
            }
        return decodeValue(parsed)
    }

    /** Decodes an already-parsed value (used by tests and the in-process transport). */
    public fun decodeValue(parsed: JsonValue): RpcDecodeResult {
        if (parsed is JsonValue.Arr) {
            return rejected(
                RpcId.Null,
                JsonRpcError.invalidRequest("batch requests are not supported by MCP"),
            )
        }
        val obj =
            parsed as? JsonValue.Obj
                ?: return rejected(RpcId.Null, JsonRpcError.invalidRequest("message must be an object"))

        val idNode = obj["id"]
        val id: RpcId? = if (idNode == null) null else RpcId.fromJson(idNode)
        if (idNode != null && id == null) {
            return rejected(RpcId.Null, JsonRpcError.invalidRequest("id must be a string, integer, or null"))
        }
        val replyId = id ?: RpcId.Null

        val version = obj["jsonrpc"]?.asStringOrNull()
        if (version != "2.0") {
            return rejected(replyId, JsonRpcError.invalidRequest("jsonrpc must be \"2.0\""))
        }
        val method = obj["method"]?.asStringOrNull()
        if (method.isNullOrBlank()) {
            return rejected(replyId, JsonRpcError.invalidRequest("method must be a non-empty string"))
        }
        if (method.length > 256) {
            return rejected(replyId, JsonRpcError.invalidRequest("method name too long"))
        }
        val params = obj["params"] ?: jsonObjOf()
        if (params !is JsonValue.Obj && params !is JsonValue.Arr) {
            return rejected(replyId, JsonRpcError.invalidParams("params must be an object or array"))
        }
        val unknown = obj.keys - setOf("jsonrpc", "id", "method", "params")
        if (unknown.isNotEmpty()) {
            return rejected(
                replyId,
                JsonRpcError.invalidRequest("unknown top-level fields: ${unknown.sorted().joinToString()}"),
            )
        }
        return if (id == null) {
            RpcDecodeResult.Ok(RpcInbound.Notification(method, params))
        } else {
            RpcDecodeResult.Ok(RpcInbound.Request(id, method, params))
        }
    }

    private fun rejected(
        id: RpcId,
        error: JsonRpcError,
    ): RpcDecodeResult = RpcDecodeResult.Rejected(RpcOutbound.Failure(id, error))
}

/** MCP protocol versions this server speaks, newest first. */
public object McpProtocol {
    public const val LATEST: String = "2025-06-18"
    public val SUPPORTED: List<String> = listOf("2025-06-18", "2025-03-26", "2024-11-05")

    /** True when [version] is one of [SUPPORTED]. */
    public fun isSupported(version: String): Boolean = version in SUPPORTED

    /**
     * Negotiates a version: echoes the client's when supported, otherwise
     * answers with [LATEST] so the client can decide to disconnect (per spec).
     */
    public fun negotiate(requested: String?): String = if (requested != null && isSupported(requested)) requested else LATEST
}

/** Well-known MCP method names handled by the thin server. */
public object McpMethods {
    public const val INITIALIZE: String = "initialize"
    public const val INITIALIZED: String = "notifications/initialized"
    public const val PING: String = "ping"
    public const val TOOLS_LIST: String = "tools/list"
    public const val TOOLS_CALL: String = "tools/call"
    public const val CANCELLED: String = "notifications/cancelled"
    public const val PROGRESS: String = "notifications/progress"

    /** Methods a client may call; anything else is method-not-found. */
    public val CLIENT_METHODS: Set<String> = setOf(INITIALIZE, PING, TOOLS_LIST, TOOLS_CALL)

    /** Notifications a client may send without a response. */
    public val CLIENT_NOTIFICATIONS: Set<String> = setOf(INITIALIZED, CANCELLED)
}
